(ns sepal.app.tiles-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]
            [sepal.app.tiles :as tiles]
            [sepal.app.tiles.fixture :as fixture])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.net InetSocketAddress]
           [java.util.concurrent CountDownLatch Executors TimeUnit]))

(def ^:private archive
  (fixture/archive {[0 0 0] (.getBytes "zero") [1 1 0] (.getBytes "one")}))

(defn- counting-upstream
  "An upstream over `archive` that counts its reads. `down` makes every call throw."
  [version reads down]
  (reify tiles/Upstream
    (version [_] (when @down (throw (java.io.IOException. "down"))) version)
    (read-range [_ _ offset length]
      (when @down (throw (java.io.IOException. "down")))
      (swap! reads inc)
      (java.util.Arrays/copyOfRange ^bytes archive (int offset)
                                    (int (min (alength ^bytes archive) (+ offset length)))))))

(defn- slice [offset length]
  (java.util.Arrays/copyOfRange ^bytes archive (int offset)
                                (int (min (alength ^bytes archive) (+ offset length)))))

(defn- tile-path [cache-dir version z x y]
  (fs/path cache-dir (tiles/version-dir version) (str z) (str x) (str y)))

(deftest test-cache
  (fs/with-temp-dir [dir {}]
    (let [reads (atom 0)
          down (atom false)
          cache-dir (str dir)
          source #(tiles/proxy-source {:upstream (counting-upstream % reads down) :cache-dir cache-dir})
          v1 (source "v1")]
      (testing "a miss reads the upstream and writes the cache"
        (is (= "zero" (String. ^bytes (:bytes (tiles/tile v1 0 0 0)))))
        (is (fs/exists? (tile-path cache-dir "v1" 0 0 0))))
      (testing "a hit does not touch the upstream"
        (let [before @reads]
          (is (= :ok (:status (tiles/tile v1 0 0 0))))
          (is (= before @reads))))
      (testing "a tile the archive does not hold is absent"
        (is (= :absent (:status (tiles/tile v1 1 0 0)))))
      (testing "a new version is picked up by a miss"
        (let [before @reads]
          (is (= :ok (:status (tiles/tile (source "v2") 1 1 0))))
          (is (< before @reads))
          (is (fs/exists? (tile-path cache-dir "v2" 1 1 0)))))
      (testing "with the upstream down, a fresh source serves the last version's cache"
        (reset! down true)
        (let [offline (source "v3")]
          (is (= :ok (:status (tiles/tile offline 1 1 0))))
          (is (= {:tile-compression 1 :tile-type 1} (:meta (tiles/tile offline 1 1 0))))
          (is (= :unavailable (:status (tiles/tile offline 0 0 0))) "not cached under v2"))))))

(deftest test-cached-tile-needs-no-upstream
  (fs/with-temp-dir [dir {}]
    (let [cache-dir (str dir)
          calls (atom 0)
          down (atom false)]
      (tiles/tile (tiles/proxy-source {:upstream (counting-upstream "v1" (atom 0) down) :cache-dir cache-dir})
                  0 0 0)
      (let [fresh (tiles/proxy-source {:upstream (reify tiles/Upstream
                                                   (version [_] (swap! calls inc) (throw (java.io.IOException. "down")))
                                                   (read-range [_ _ _ _] (swap! calls inc) (throw (java.io.IOException. "down"))))
                                       :cache-dir cache-dir})]
        (is (= :ok (:status (tiles/tile fresh 0 0 0))))
        (is (zero? @calls))))))

(deftest test-no-retry-within-backoff
  (fs/with-temp-dir [dir {}]
    (let [calls (atom 0)
          source (tiles/proxy-source {:upstream (reify tiles/Upstream
                                                  (version [_] (swap! calls inc) (throw (java.io.IOException. "down")))
                                                  (read-range [_ _ _ _] (throw (java.io.IOException. "down"))))
                                      :cache-dir (str dir)})]
      (is (= [:unavailable :unavailable :unavailable]
             (map #(:status (tiles/tile source 0 0 %)) [0 0 0])))
      (is (= 1 @calls)))))

(deftest test-changed-upstream-reconnects
  (fs/with-temp-dir [dir {}]
    (let [ver (atom "v1")
          stale (atom false)
          expected (atom [])
          cache-dir (str dir)
          source (tiles/proxy-source {:upstream (reify tiles/Upstream
                                                  (version [_] @ver)
                                                  (read-range [_ version offset length]
                                                    (swap! expected conj version)
                                                    (when @stale
                                                      (reset! stale false)
                                                      (throw (ex-info "changed" {:reason :changed})))
                                                    (slice offset length)))
                                      :cache-dir cache-dir})]
      (is (= :ok (:status (tiles/tile source 0 0 0))))
      (reset! ver "v2")
      (reset! stale true)
      (is (= :unavailable (:status (tiles/tile source 1 1 0))))
      (is (= :ok (:status (tiles/tile source 1 1 0))))
      (is (fs/exists? (tile-path cache-dir "v2" 1 1 0)))
      (is (not (fs/exists? (tile-path cache-dir "v1" 1 1 0))))
      (is (= "v2" (last @expected)) "reads after the reconnect expect the new version"))))

(deftest test-reader-keeps-its-version
  (fs/with-temp-dir [dir {}]
    (let [path (fs/path dir "planet.pmtiles")
          write! #(fs/write-bytes path (fixture/archive {[0 0 0] (.getBytes %)}))
          _ (write! "zero")
          up (tiles/upstream (str path))
          v1 (tiles/version up)]
      (is (= 127 (alength ^bytes (tiles/read-range up v1 0 127))))
      (write! "a longer tile body")
      (tiles/version up)
      (is (= :changed (:reason (try (tiles/read-range up v1 0 127)
                                    (catch clojure.lang.ExceptionInfo e (ex-data e)))))
          "a reader opened on the old build cannot read the new file"))))

(deftest test-stale-change-keeps-newer-connection
  (fs/with-temp-dir [dir {}]
    (let [source* (atom nil)
          newer {:version "newer" :reader nil :meta {}}
          source (tiles/proxy-source {:upstream (reify tiles/Upstream
                                                  (version [_] "v1")
                                                  (read-range [_ _ offset length]
                                                    (when (> offset 127)
                                                      ;; Another request reconnects while this one reads.
                                                      (reset! (:state @source*) {:conn newer})
                                                      (throw (ex-info "changed" {:reason :changed})))
                                                    (slice offset length)))
                                      :cache-dir (str dir)})]
      (reset! source* source)
      (is (= :unavailable (:status (tiles/tile source 0 0 0))))
      (is (identical? newer (:conn @(:state source)))))))

(deftest test-range-refused
  (fs/with-temp-dir [dir {}]
    (let [refuse (atom false)
          cache-dir (str dir)
          source (tiles/proxy-source {:upstream (reify tiles/Upstream
                                                  (version [_] "v1")
                                                  (read-range [_ _ offset length]
                                                    (when @refuse
                                                      (throw (ex-info "no range" {:reason :no-range})))
                                                    (slice offset length)))
                                      :cache-dir cache-dir})]
      (is (= :ok (:status (tiles/tile source 0 0 0))))
      (reset! refuse true)
      (is (= :unavailable (:status (tiles/tile source 1 1 0))))
      (is (not (fs/exists? (tile-path cache-dir "v1" 1 1 0)))))))

(deftest test-unsupported-tile-compression
  (doseq [compression [3 4]]
    (fs/with-temp-dir [dir {}]
      (let [path (fs/path dir "planet.pmtiles")
            _ (fs/write-bytes path (fixture/archive {[0 0 0] (.getBytes "zero")} :tile-compression compression))
            source (tiles/proxy-source {:upstream (str path) :cache-dir (str (fs/path dir "cache"))})]
        (testing (str "tile compression " compression " is refused as a failed connect")
          (is (= :unavailable (:status (tiles/tile source 0 0 0))))
          (is (some? (:failed-at @(:state source))))
          (is (not (fs/exists? (fs/path dir "cache" "current")))))))))

(defn- with-server
  "Call `f` with the URL of a server on 127.0.0.1 that answers with `handle`, a
  function of the HttpExchange."
  [handle f]
  (let [server (doto (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
                 (.createContext "/" (reify HttpHandler
                                       (handle [_ exchange]
                                         (try (handle exchange)
                                              (catch Exception _)
                                              (finally (.close ^HttpExchange exchange))))))
                 (.setExecutor (Executors/newCachedThreadPool))
                 (.start))]
    (try
      (f (str "http://127.0.0.1:" (.getPort (.getAddress server)) "/planet.pmtiles"))
      (finally
        (.stop server 0)))))

(defn- respond [^HttpExchange exchange status headers ^bytes body]
  (doseq [[k v] headers] (.add (.getResponseHeaders exchange) k v))
  (.sendResponseHeaders exchange status (if (seq body) (alength body) -1))
  (when (seq body) (.write (.getResponseBody exchange) body)))

(defn- request-header [^HttpExchange exchange k]
  (.getFirst (.getRequestHeaders exchange) k))

(defn- reason [f]
  (try (f) nil
       (catch clojure.lang.ExceptionInfo e (:reason (ex-data e)))))

(deftest test-http-range-read
  (let [ranges (atom [])]
    (with-server (fn [exchange]
                   (let [range (request-header exchange "Range")
                         [_ from to] (re-find #"bytes=(\d+)-(\d+)" range)]
                     (swap! ranges conj range)
                     (respond exchange 206 {} (slice (parse-long from)
                                                     (inc (- (parse-long to) (parse-long from)))))))
      (fn [url]
        (let [up (tiles/upstream url)]
          (is (= (seq (slice 127 10)) (seq (tiles/read-range up "v1" 127 10))))
          (is (= ["bytes=127-136"] @ranges)))))))

(deftest test-http-ignored-range
  (let [release (CountDownLatch. 1)]
    (with-server (fn [^HttpExchange exchange]
                   ;; A whole archive's worth of body that never finishes.
                   (.sendResponseHeaders exchange 200 (* 1024 1024 1024))
                   (.write (.getResponseBody exchange) (byte-array 65536))
                   (.flush (.getResponseBody exchange))
                   (.await release 10 TimeUnit/SECONDS))
      (fn [url]
        (let [up (tiles/upstream url :timeout-ms 5000)
              start (System/currentTimeMillis)]
          (is (= :no-range (reason #(tiles/read-range up "v1" 0 127))))
          (is (< (- (System/currentTimeMillis) start) 2000) "the body is not read")
          (.countDown release))))))

(deftest test-http-etag-guards-the-range
  (let [etag (atom nil)
        if-match (atom [])]
    (with-server (fn [^HttpExchange exchange]
                   (if (= "HEAD" (.getRequestMethod exchange))
                     (respond exchange 200 {"ETag" @etag} nil)
                     (do (swap! if-match conj (request-header exchange "If-Match"))
                         (if (request-header exchange "If-Match")
                           (respond exchange 412 {} nil)
                           (respond exchange 206 {} (slice 0 127))))))
      (fn [url]
        (let [up (tiles/upstream url)]
          (testing "a strong ETag is sent as If-Match, and a mismatch is a change"
            (reset! etag "\"abc\"")
            (is (= :changed (reason #(tiles/read-range up (tiles/version up) 0 127))))
            (is (= ["\"abc\""] @if-match)))
          (testing "a weak ETag cannot guard a range, so none is sent"
            (reset! etag "W/\"abc\"")
            (reset! if-match [])
            (is (= 127 (alength ^bytes (tiles/read-range up (tiles/version up) 0 127))))
            (is (= [nil] @if-match))))))))

(deftest test-http-stalled-body
  (let [release (CountDownLatch. 1)]
    (with-server (fn [^HttpExchange exchange]
                   (.sendResponseHeaders exchange 206 127)
                   (.write (.getResponseBody exchange) (byte-array 10))
                   (.flush (.getResponseBody exchange))
                   (.await release 10 TimeUnit/SECONDS))
      (fn [url]
        (let [up (tiles/upstream url :timeout-ms 300)
              start (System/currentTimeMillis)
              result (try (tiles/read-range up "v1" 0 127)
                          (catch Exception e e))]
          (.countDown release)
          (is (instance? Exception result) (str "got " (pr-str result)))
          (is (< (- (System/currentTimeMillis) start) 3000)))))))
