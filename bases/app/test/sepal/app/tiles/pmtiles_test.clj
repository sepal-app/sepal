(ns sepal.app.tiles.pmtiles-test
  (:require [clojure.test :refer [deftest is testing]]
            [sepal.app.tiles.fixture :as fixture]
            [sepal.app.tiles.pmtiles :as pmtiles]))

(deftest test-tile-id
  ;; The PMTiles spec's own examples, and the last tile of zoom 2's curve.
  (is (= 0 (pmtiles/tile-id 0 0 0)))
  (is (= 1 (pmtiles/tile-id 1 0 0)))
  (is (= 2 (pmtiles/tile-id 1 0 1)))
  (is (= 3 (pmtiles/tile-id 1 1 1)))
  (is (= 4 (pmtiles/tile-id 1 1 0)))
  (is (= 5 (pmtiles/tile-id 2 0 0)))
  (is (= 20 (pmtiles/tile-id 2 3 0))))

(defn- reader [^bytes archive]
  (pmtiles/open (fn [offset length]
                  (java.util.Arrays/copyOfRange archive (int offset)
                                                (int (min (alength archive) (+ offset length)))))))

(def ^:private tiles
  {[0 0 0] (.getBytes "zero")
   [1 1 0] (.getBytes "one")
   [2 3 0] (.getBytes "two")})

(deftest test-reads-tiles
  (doseq [opts [{} {:leaf? true} {:gzip? true} {:leaf? true :gzip? true} {:leaf-size 1 :gzip? true}]]
    (testing (pr-str opts)
      (let [r (reader (fixture/archive tiles opts))]
        (doseq [[[z x y] bs] tiles]
          (is (= (seq bs) (seq (pmtiles/tile-bytes r z x y))) (pr-str [z x y])))
        (is (nil? (pmtiles/tile-bytes r 2 0 0)) "a tile the archive does not hold")))))

(deftest test-leaf-cache-is-bounded
  (let [tiles (into {} (for [x (range 16) y (range 16)] [[4 x y] (.getBytes (str x "/" y))]))
        r (reader (fixture/archive tiles :leaf-size 2))
        cap @#'pmtiles/max-leaves
        sizes (for [[[z x y] bs] tiles]
                (do (is (= (seq bs) (seq (pmtiles/tile-bytes r z x y))) (pr-str [z x y]))
                    (count @(:leaves r))))]
    (is (= cap (apply max sizes)) "128 leaves are read, and at most the cap are kept")))

(deftest test-refuses-other-files
  (is (thrown-with-msg? clojure.lang.ExceptionInfo #"PMTiles"
                        (reader (byte-array 200)))))
