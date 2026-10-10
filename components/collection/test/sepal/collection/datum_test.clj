(ns sepal.collection.datum-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [sepal.app.test.system :refer [*db* default-system-fixture]]
            [sepal.collection.interface.datum :as datum]
            [sepal.database.interface :as db.i]))

(use-fixtures :once default-system-fixture)

(deftest test-every-offered-datum-has-a-definition
  (is (= (set (map first datum/datum-options))
         (set (map :spatial-ref-sys/srid
                   (db.i/execute! *db* ["select srid from spatial_ref_sys"]))))))

(deftest test-ed50-converts-to-wgs-84
  ;; What SpatiaLite's full InitSpatialMetaData table gives for this point, to
  ;; within 1e-4 degrees (about 10 m) since the result follows the installed PROJ.
  (let [row (db.i/execute-one! *db* [(str "select ST_X(ST_Transform(MakePoint(2.35, 48.85, 4230), 4326)) as point__x, "
                                          "ST_Y(ST_Transform(MakePoint(2.35, 48.85, 4230), 4326)) as point__y")])]
    (is (< (abs (- 2.3487263930733024 (:point/x row))) 1e-4))
    (is (< (abs (- 48.84908835178697 (:point/y row))) 1e-4))))
