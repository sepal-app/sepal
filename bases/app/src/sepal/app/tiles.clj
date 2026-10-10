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
  (:import [java.io RandomAccessFile]))

(defprotocol Upstream
  (version [this] "A name for this build of the archive, safe as a directory name.")
  (read-range [this offset length] "Up to `length` bytes from `offset`."))

(defn- safe-name [s]
  (not-empty (str/replace (str s) #"[^A-Za-z0-9._-]" "")))

(defrecord HttpUpstream [url]
  Upstream
  (version [_]
    (let [{:keys [headers]} (http/head url {:connect-timeout 5000})]
      (or (safe-name (get headers "etag"))
          (safe-name (str (get headers "last-modified") "-" (get headers "content-length")))
          "unversioned")))
  (read-range [_ offset length]
    (let [{:keys [status body]} (http/get url {:headers {"range" (format "bytes=%d-%d" offset (+ offset length -1))}
                                               :as :byte-array
                                               :connect-timeout 5000})]
      (when-not (= 206 status)
        (throw (ex-info "The tile upstream ignored a range request" {:reason :no-range :status status})))
      body)))

(defrecord FileUpstream [path]
  Upstream
  (version [_]
    (str (fs/size path) "-" (.toMillis (fs/last-modified-time path))))
  (read-range [_ offset length]
    (with-open [f (RandomAccessFile. (str path) "r")]
      (let [buf (byte-array (max 0 (min length (- (.length f) offset))))]
        (.seek f offset)
        (.readFully f buf)
        buf))))

(defn upstream [location]
  (if (re-find #"^https?://" location)
    (->HttpUpstream location)
    (->FileUpstream location)))

(defn proxy-source
  "Tiles from `location`, a URL, a path or an Upstream, cached under
  `cache-dir`. Nothing is fetched until the first tile is asked for."
  [{location :upstream :keys [cache-dir]}]
  {:upstream (if (string? location) (upstream location) location)
   :cache-dir cache-dir
   :state (atom nil)})

(defn- connect!
  "Open the archive and record its version as the current one."
  [{:keys [upstream cache-dir state]}]
  (locking state
    (or @state
        (let [v (version upstream)
              reader (pmtiles/open #(read-range upstream %1 %2))
              meta (select-keys (:header reader) [:tile-compression :tile-type])]
          (fs/create-dirs (fs/path cache-dir v))
          (spit (str (fs/path cache-dir v "meta.edn")) (pr-str meta))
          (spit (str (fs/path cache-dir "current")) v)
          (reset! state {:version v :reader reader :meta meta})))))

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

(defn tile
  "The tile from the cache or the upstream. :absent when the archive does not
  hold it; :unavailable when it is not cached and the upstream cannot be read."
  [{:keys [cache-dir] :as source} z x y]
  (let [connected (try (connect! source)
                       (catch Exception e
                         (log/warn e "Tile upstream unreachable")
                         nil))
        {:keys [version reader meta]} (or connected (last-known source))]
    (if-not version
      {:status :unavailable}
      (let [path (fs/path cache-dir version (str z) (str x) (str y))]
        (cond
          (fs/exists? path) {:status :ok :bytes (fs/read-all-bytes path) :meta meta}
          (nil? reader) {:status :unavailable}
          :else (try
                  (if-let [bs (pmtiles/tile-bytes reader z x y)]
                    (do (write! path bs)
                        {:status :ok :bytes bs :meta meta})
                    {:status :absent})
                  (catch Exception e
                    (log/warn e "Tile upstream read failed" {:z z :x x :y y})
                    {:status :unavailable})))))))
