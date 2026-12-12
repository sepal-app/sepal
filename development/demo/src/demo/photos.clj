(ns demo.photos
  "The demo's photos, staged in the media bucket.

  No photo is committed. `photos.edn` names each one by the URL it was
  published at and its SHA-256, and `stage!` downloads it to a local cache and
  uploads it to `_demo-media/` in the media bucket. A garden's key prefix is its
  slug followed by a slash, and a slug cannot start with an underscore, so no
  garden can reach that prefix: it holds the baseline that each media row's own
  object is copied from."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [integrant.core :as ig]
            [sepal.app.main :as main]
            [sepal.aws-s3.interface :as aws-s3.i])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Redirect HttpRequest
            HttpResponse$BodyHandlers]
           [java.security MessageDigest]
           [java.time Duration]
           [software.amazon.awssdk.core.checksums RequestChecksumCalculation]
           [software.amazon.awssdk.core.sync RequestBody]
           [software.amazon.awssdk.regions Region]
           [software.amazon.awssdk.services.s3 S3Client S3ClientBuilder]
           [software.amazon.awssdk.services.s3.model CopyObjectRequest PutObjectRequest]))

(def default-bucket "sepal-media")

(def staging-prefix "_demo-media/")

(defn read-photos
  "`data-dir/photos.edn`, or no photos when the dataset has none."
  [data-dir]
  (let [file (fs/file data-dir "photos.edn")]
    (if (fs/exists? file)
      (edn/read-string (slurp file))
      [])))

(defn- checksum [^bytes bs]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256") bs)]
    (apply str (map #(format "%02x" %) digest))))

(defn- http-get
  "The body at `url`, as bytes. Anything but a 200 is an error."
  [url]
  (let [client (-> (HttpClient/newBuilder)
                   (.followRedirects HttpClient$Redirect/NORMAL)
                   (.connectTimeout (Duration/ofSeconds 30))
                   (.build))
        response (.send client
                        (-> (HttpRequest/newBuilder (URI. url))
                            (.timeout (Duration/ofMinutes 1))
                            (.build))
                        (HttpResponse$BodyHandlers/ofByteArray))]
    (when-not (= 200 (.statusCode response))
      (throw (ex-info (format "GET %s answered %d" url (.statusCode response))
                      {:url url :status (.statusCode response)})))
    (.body response)))

(defn s3-client
  "An S3 client on the settings `sepal.app.main/env-opts` reads, the same ones
  a garden started from this environment would use.

  env-opts also insists on SEPAL_SECRET, which nothing here uses, so a missing
  one is filled in rather than demanded.

  Checksums are sent only when an operation requires one. By default the SDK
  streams an upload with a trailing checksum, which Garage, the local S3,
  rejects as an invalid payload signature."
  []
  (let [env (merge {"SEPAL_SECRET" "unused-by-the-demo-build"} (System/getenv))
        {:keys [access-key-id secret-access-key endpoint-override region] :as s3}
        (get-in (main/env-opts env) [:process :s3])]
    (when-not s3
      (throw (ex-info "No S3 settings: set AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY, AWS_S3_ENDPOINT and AWS_REGION"
                      {})))
    (let [builder ^S3ClientBuilder (S3Client/builder)]
      (.credentialsProvider builder (ig/init-key ::aws-s3.i/credentials-provider
                                                 {:access-key-id access-key-id
                                                  :secret-access-key secret-access-key}))
      (.requestChecksumCalculation builder RequestChecksumCalculation/WHEN_REQUIRED)
      (when region (.region builder (Region/of region)))
      (when endpoint-override (.endpointOverride builder (URI. endpoint-override)))
      (.build builder))))

(defn s3-put
  "Upload the file at `path` to `key` in `bucket`."
  [^S3Client client bucket key {:keys [path media-type]}]
  (.putObject client
              ^PutObjectRequest (-> (PutObjectRequest/builder)
                                    (.bucket bucket)
                                    (.key key)
                                    (.contentType media-type)
                                    (.build))
              (RequestBody/fromFile (fs/file path))))

(defn s3-copy
  "Copy `from-key` to `to-key` within `bucket`."
  [^S3Client client bucket from-key to-key]
  (.copyObject client
               ^CopyObjectRequest (-> (CopyObjectRequest/builder)
                                      (.sourceBucket bucket)
                                      (.sourceKey from-key)
                                      (.destinationBucket bucket)
                                      (.destinationKey to-key)
                                      (.build))))

(defn- cached!
  "The path of `photo` in `cache-dir`, downloading it unless a file with the
  right checksum is already there. A download that does not match is refused
  and not written."
  [cache-dir fetch-fn {:keys [file source sha256] :as photo}]
  (let [path (fs/path cache-dir file)]
    (when-not (and (fs/exists? path)
                   (= sha256 (checksum (fs/read-all-bytes path))))
      (let [bs (fetch-fn source)
            actual (checksum bs)]
        (when-not (= sha256 actual)
          (throw (ex-info (format "%s from %s has SHA-256 %s, not the %s photos.edn records"
                                  file source actual sha256)
                          {:photo photo :sha256 actual})))
        (fs/create-dirs cache-dir)
        (fs/write-bytes path bs)))
    path))

(defn stage!
  "Make sure every photo is in `cache-dir` and at `_demo-media/<file>` in
  `bucket`. Returns `{file size-in-bytes}`.

  `fetch-fn` takes a URL and returns its bytes. `head-fn` takes a bucket and a
  key and is truthy when the object exists. `put-fn` takes a bucket, a key and
  `{:path :media-type}`. They default to an HTTP GET and to S3 through the
  settings a garden reads, and the S3 client is only made when one of them is
  used."
  [{:keys [photos cache-dir bucket fetch-fn head-fn put-fn]
    :or {bucket default-bucket
         fetch-fn http-get}}]
  (let [client (delay (s3-client))
        head-fn (or head-fn #(aws-s3.i/head-object @client %1 %2))
        put-fn (or put-fn #(s3-put @client %1 %2 %3))]
    (into {}
          (for [{:keys [file media-type] :as photo} photos
                :let [path (cached! cache-dir fetch-fn photo)
                      key (str staging-prefix file)]]
            (do
              (when-not (head-fn bucket key)
                (put-fn bucket key {:path (str path) :media-type media-type}))
              [file (fs/size path)])))))
