(ns sepal.spatial.interface
  "Geometry SQL and GeoJSON in one place. The SQL helpers return HoneySQL
  expressions; the GeoJSON helpers return plain maps the caller serialises."
  (:require [sepal.spatial.core :as core]))

(def default-srid
  "WGS-84, what the map draws in."
  core/default-srid)

(defn point [lng lat srid] (core/point lng lat srid))
(defn x [geom] (core/x geom))
(defn y [geom] (core/y geom))
(defn srid [geom] (core/srid geom))

(defn transform
  "`geom` converted to `srid`, or unchanged when its own SRID has no
  definition in spatial_ref_sys."
  [geom srid]
  (core/transform geom srid))

(defn point-geometry [lng lat] (core/point-geometry lng lat))
(defn feature [geometry properties] (core/feature geometry properties))
(defn feature-collection [features] (core/feature-collection features))
