(ns sepal.spatial.core)

(def default-srid 4326)

(defn point [lng lat srid]
  [:MakePoint lng lat srid])

(defn x [geom] [:ST_X geom])
(defn y [geom] [:ST_Y geom])
(defn srid [geom] [:ST_SRID geom])

(defn transform [geom to-srid]
  ;; ST_Transform throws for an SRID spatial_ref_sys does not define, which
  ;; would fail the whole query, so such a geometry passes through.
  [:case [:exists {:select [1]
                   :from [:spatial_ref_sys]
                   :where [:= :srid [:ST_SRID geom]]}]
   [:ST_Transform geom to-srid]
   :else geom])

(defn point-geometry [lng lat]
  {:type "Point" :coordinates [lng lat]})

(defn feature [geometry properties]
  {:type "Feature" :geometry geometry :properties properties})

(defn feature-collection [features]
  {:type "FeatureCollection" :features (vec features)})
