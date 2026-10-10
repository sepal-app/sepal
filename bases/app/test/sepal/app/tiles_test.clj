(ns sepal.app.tiles-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing]]
            [sepal.app.tiles :as tiles]
            [sepal.app.tiles.fixture :as fixture]))

(def ^:private archive
  (fixture/archive {[0 0 0] (.getBytes "zero") [1 1 0] (.getBytes "one")}))

(defn- counting-upstream
  "An upstream over `archive` that counts its reads. `down` makes every call throw."
  [version reads down]
  (reify tiles/Upstream
    (version [_] (when @down (throw (java.io.IOException. "down"))) version)
    (read-range [_ offset length]
      (when @down (throw (java.io.IOException. "down")))
      (swap! reads inc)
      (java.util.Arrays/copyOfRange ^bytes archive (int offset)
                                    (int (min (alength ^bytes archive) (+ offset length)))))))

(deftest test-cache
  (fs/with-temp-dir [dir {}]
    (let [reads (atom 0)
          down (atom false)
          cache-dir (str dir)
          source #(tiles/proxy-source {:upstream (counting-upstream % reads down) :cache-dir cache-dir})
          v1 (source "v1")]
      (testing "a miss reads the upstream and writes the cache"
        (is (= "zero" (String. ^bytes (:bytes (tiles/tile v1 0 0 0)))))
        (is (fs/exists? (fs/path cache-dir "v1" "0" "0" "0"))))
      (testing "a hit does not touch the upstream"
        (let [before @reads]
          (is (= :ok (:status (tiles/tile v1 0 0 0))))
          (is (= before @reads))))
      (testing "a tile the archive does not hold is absent"
        (is (= :absent (:status (tiles/tile v1 1 0 0)))))
      (testing "a new version misses"
        (let [before @reads]
          (is (= :ok (:status (tiles/tile (source "v2") 0 0 0))))
          (is (< before @reads))))
      (testing "with the upstream down, a fresh source serves the last version's cache"
        (reset! down true)
        (let [offline (source "v3")]
          (is (= :ok (:status (tiles/tile offline 0 0 0))))
          (is (= {:tile-compression 1 :tile-type 1} (:meta (tiles/tile offline 0 0 0))))
          (is (= :unavailable (:status (tiles/tile offline 1 1 0))) "not cached under v2"))))))
