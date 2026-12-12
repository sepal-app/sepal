(ns demo.photos
  "The demo's photos, in the media bucket.

  No photo is committed. Each was uploaded once, by hand, to `_demo-media/` in
  the media bucket, and `photos.edn` names it with its size and SHA-256. A
  garden's key prefix is its slug followed by a slash, and a slug cannot start
  with an underscore, so no garden can reach that prefix: it holds the baseline
  that each media row's own object is copied from."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [integrant.core :as ig]
            [sepal.app.main :as main]
            [sepal.aws-s3.interface :as aws-s3.i])
  (:import [java.net URI]
           [software.amazon.awssdk.core.checksums RequestChecksumCalculation]
           [software.amazon.awssdk.regions Region]
           [software.amazon.awssdk.services.s3 S3Client S3ClientBuilder]
           [software.amazon.awssdk.services.s3.model CopyObjectRequest]))

(def default-bucket "sepal-media")

(def staging-prefix "_demo-media/")

(defn read-photos
  "`data-dir/photos.edn`, or no photos when the dataset has none."
  [data-dir]
  (let [file (fs/file data-dir "photos.edn")]
    (if (fs/exists? file)
      (edn/read-string (slurp file))
      [])))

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

(defn staged-sizes
  "Every photo's size, as `{file size-in-bytes}`, after checking that each is at
  `_demo-media/<file>` in `bucket` with the size `photos.edn` records. Throws
  naming every photo that is missing or a different size, which is how an old
  copy left at the same key shows up.

  `head-fn` takes a bucket and a key and returns `{:content-length n}`, or nil
  when there is no object. It defaults to S3 through the settings a garden
  reads, and the S3 client is only made when it is used."
  [{:keys [photos bucket head-fn]
    :or {bucket default-bucket}}]
  (let [client (delay (s3-client))
        head-fn (or head-fn #(aws-s3.i/head-object @client %1 %2))
        problems (keep (fn [{:keys [file size]}]
                         (let [key (str staging-prefix file)
                               object (head-fn bucket key)]
                           (cond
                             (nil? object)
                             (format "%s is not in %s" key bucket)

                             (not= size (:content-length object))
                             (format "%s is %d bytes, not the %d photos.edn records"
                                     key (:content-length object) size))))
                       photos)]
    (when (seq problems)
      (throw (ex-info (str/join \newline (cons "The demo's photos are not staged:" problems))
                      {:problems (vec problems)})))
    (into {} (map (juxt :file :size)) photos)))
