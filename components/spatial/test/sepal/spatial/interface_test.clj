(ns sepal.spatial.interface-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [sepal.app.test.system :refer [*db* default-system-fixture]]
            [sepal.database.interface :as db.i]
            [sepal.spatial.interface :as spatial.i]))

(use-fixtures :once default-system-fixture)

(defn- converted [lng lat srid]
  (let [geo (spatial.i/transform (spatial.i/point lng lat srid) spatial.i/default-srid)]
    (db.i/execute-one! *db* {:select [[(spatial.i/x geo) :point__x]
                                      [(spatial.i/y geo) :point__y]
                                      [(spatial.i/srid geo) :point__srid]]})))

(deftest test-sql
  (is (= [:MakePoint -88.77 17.25 4326] (spatial.i/point -88.77 17.25 4326)))
  (is (= [:ST_X :g] (spatial.i/x :g)))
  (is (= [:ST_Y :g] (spatial.i/y :g)))
  (is (= [:ST_SRID :g] (spatial.i/srid :g))))

(deftest test-transform
  (testing "WGS-84 is unchanged"
    (is (= {:point/x -88.77 :point/y 17.25 :point/srid 4326}
           (converted -88.77 17.25 4326))))
  (testing "ED50 converts to the position SpatiaLite's full table gives"
    ;; Within about 10 m: the result follows the installed PROJ version.
    (let [{:point/keys [x y srid]} (converted 2.35 48.85 4230)]
      (is (< (abs (- 2.3487263930733024 x)) 1e-4))
      (is (< (abs (- 48.84908835178697 y)) 1e-4))
      (is (= 4326 srid))))
  (testing "an SRID with no definition is returned as stored rather than failing"
    (is (= {:point/x 1.0 :point/y 2.0 :point/srid 5102}
           (converted 1.0 2.0 5102)))))

(deftest test-geojson
  (is (= {:type "FeatureCollection"
          :features [{:type "Feature"
                      :geometry {:type "Point" :coordinates [-88.77 17.25]}
                      :properties {:id 1}}]}
         (spatial.i/feature-collection
           [(spatial.i/feature (spatial.i/point-geometry -88.77 17.25) {:id 1})]))))
