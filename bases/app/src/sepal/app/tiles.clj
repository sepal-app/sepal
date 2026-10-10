(ns sepal.app.tiles
  "Basemap tiles served from an upstream PMTiles archive through a disk cache.
  Tiles cached under the archive's version keep being served when the upstream
  goes away."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.tools.logging :as log]
            [hato.client :as http]
            [sepal.app.tiles.pmtiles :as pmtiles])
  (:import [java.io InputStream RandomAccessFile]
           [java.security MessageDigest]
           [java.util.concurrent Executors ScheduledExecutorService ThreadFactory TimeUnit]))

(defprotocol Upstream
  (version [this] "A string naming this build of the archive.")
  (read-range [this version offset length]
    "Up to `length` bytes from `offset`, as long as the archive is still the build
    `version` named. Otherwise throws ex-data with :reason :changed."))

(def ^:private request-timeout-ms
  "How long an upstream request may take for its headers, and again for its body."
  15000)

(def ^:private retry-after-ms
  "How long a failed connection is not retried."
  30000)

(defn version-dir
  "The cache directory name for a version string, which may be any text."
  [v]
  (let [md (MessageDigest/getInstance "SHA-1")]
    (apply str (map #(format "%02x" %) (.digest md (.getBytes (str v) "UTF-8"))))))

(defn- changed [message data]
  (ex-info message (assoc data :reason :changed)))

(defn- file-version [path]
  (str (fs/size path) "-" (.toMillis (fs/last-modified-time path))))

(defonce ^:private watchdog
  (delay
    (Executors/newSingleThreadScheduledExecutor
      (reify ThreadFactory
        (newThread [_ r]
          (doto (Thread. ^Runnable r "sepal-tile-watchdog")
            (.setDaemon true)))))))

(defn- read-within
  "Up to `length` bytes of `in`, closing it if they have not arrived within
  `timeout-ms`. On JDK 25 hato's timeout stops at the headers, so a stalled body
  would otherwise block the read, and under connect! every miss behind it."
  [^InputStream in length timeout-ms]
  (let [task (.schedule ^ScheduledExecutorService @watchdog
                        ^Runnable (fn []
                                    (try (.close in)
                                         (catch Exception _)))
                        (long timeout-ms)
                        TimeUnit/MILLISECONDS)]
    (try
      (.readNBytes in (int length))
      (finally
        (.cancel task false)))))

(defrecord HttpUpstream [url client timeout-ms]
  Upstream
  (version [_]
    (let [{:keys [headers]} (http/head url {:http-client client
                                            :timeout timeout-ms
                                            :decompress-body false})]
      (or (get headers "etag")
          (str (get headers "last-modified") "-" (get headers "content-length")))))
  (read-range [_ version offset length]
    (let [{:keys [status body]}
          (http/get url {:http-client client
                         :timeout timeout-ms
                         :as :stream
                         :decompress-body false
                         :throw-exceptions? false
                         :headers (cond-> {"range" (format "bytes=%d-%d" offset (+ offset length -1))}
                                    ;; Only a strong ETag, which is quoted, can guard a range.
                                    (str/starts-with? version "\"") (assoc "if-match" version))})]
      (with-open [^java.io.InputStream in body]
        (case (int status)
          206 (read-within in length timeout-ms)
          412 (throw (changed "The tile upstream changed" {:status status}))
          (throw (ex-info "The tile upstream ignored a range request"
                          {:reason :no-range :status status})))))))

(defrecord FileUpstream [path]
  Upstream
  (version [_] (file-version path))
  (read-range [_ version offset length]
    (let [bs (with-open [f (RandomAccessFile. (str path) "r")]
               (let [buf (byte-array (max 0 (min length (- (.length f) offset))))]
                 (.seek f offset)
                 (.readFully f buf)
                 buf))]
      ;; Checked after the read, so a file swapped in meanwhile is caught.
      (when-not (= version (file-version path))
        (throw (changed "The tile archive changed" {:path (str path)})))
      bs)))

(defn upstream [location & {:keys [timeout-ms] :or {timeout-ms request-timeout-ms}}]
  (if (re-find #"^https?://" location)
    (->HttpUpstream location
                    (http/build-http-client {:connect-timeout 5000 :redirect-policy :normal})
                    timeout-ms)
    (->FileUpstream location)))

(defn proxy-source
  "Tiles from `location`, a URL, a path or an Upstream, cached under
  `cache-dir`. Nothing is fetched until a tile is missing from the cache."
  [{location :upstream :keys [cache-dir]}]
  {:upstream (if (string? location) (upstream location) location)
   :cache-dir cache-dir
   :state (atom nil)})

(defn- connect!
  "Open the archive and record its version as the current one. Nil when it
  cannot be opened, and not tried again for `retry-after-ms`. Serialised, so
  concurrent misses open the archive once."
  [{:keys [upstream cache-dir state]}]
  (locking state
    (or (:conn @state)
        (let [failed-at (:failed-at @state)]
          (when-not (and failed-at (< (- (System/currentTimeMillis) failed-at) retry-after-ms))
            (try
              (let [raw (version upstream)
                    v (version-dir raw)
                    reader (pmtiles/open #(read-range upstream raw %1 %2))
                    meta (select-keys (:header reader) [:tile-compression :tile-type])]
                ;; The tile route can only label uncompressed and gzipped tiles.
                (when-not (#{1 2} (:tile-compression meta))
                  (throw (ex-info "Unsupported tile compression"
                                  {:reason :unsupported-tile-compression
                                   :tile-compression (:tile-compression meta)})))
                (fs/create-dirs (fs/path cache-dir v))
                (spit (str (fs/path cache-dir v "meta.edn")) (pr-str meta))
                (spit (str (fs/path cache-dir "current")) v)
                (:conn (reset! state {:conn {:version v :reader reader :meta meta}})))
              (catch Exception e
                (log/warn e "Tile upstream unreachable")
                (reset! state {:failed-at (System/currentTimeMillis)})
                nil)))))))

(defn- last-known
  "The version cached last, for when the upstream cannot be reached."
  [{:keys [cache-dir]}]
  (let [current (fs/path cache-dir "current")]
    (when (fs/exists? current)
      (let [v (str/trim (slurp (str current)))
            meta (fs/path cache-dir v "meta.edn")]
        (when (fs/exists? meta)
          {:version v :meta (edn/read-string (slurp (str meta)))})))))

(defn- write! [path ^bytes bs]
  (fs/create-dirs (fs/parent path))
  (let [tmp (fs/create-temp-file {:dir (fs/parent path)})]
    (fs/write-bytes tmp bs)
    (fs/move tmp path {:replace-existing true :atomic-move true})))

(defn- cached
  "The cached tile, from the connected version or else the last one known,
  without touching the upstream."
  [{:keys [cache-dir state] :as source} z x y]
  (let [{:keys [version meta]} (or (:conn @state) (last-known source))
        path (when version (fs/path cache-dir version (str z) (str x) (str y)))]
    (when (and path (fs/exists? path))
      {:status :ok :bytes (fs/read-all-bytes path) :meta meta})))

(defn tile
  "The tile from the cache or the upstream. :absent when the archive does not
  hold it; :unavailable when it is not cached and the upstream cannot be read."
  [{:keys [cache-dir state] :as source} z x y]
  (or (cached source z x y)
      (if-let [{:keys [version reader meta] :as conn} (connect! source)]
        (try
          (if-let [bs (pmtiles/tile-bytes reader z x y)]
            (do (write! (fs/path cache-dir version (str z) (str x) (str y)) bs)
                {:status :ok :bytes bs :meta meta})
            {:status :absent})
          (catch Exception e
            (log/warn e "Tile upstream read failed" {:z z :x x :y y})
            ;; The next request reconnects and picks up the new build.
            ;; Only the connection this request used is dropped.
            (when (= :changed (:reason (ex-data e)))
              (let [current @state]
                (when (identical? conn (:conn current))
                  (compare-and-set! state current nil))))
            {:status :unavailable}))
        {:status :unavailable})))
