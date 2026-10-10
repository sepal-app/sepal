(ns sepal.app.routes.tiles.tile
  (:require [sepal.app.http-response :as http]
            [sepal.app.tiles :as tiles]
            [zodiac.core :as z]))

(defn- content-type [tile-type]
  (case (int tile-type)
    1 "application/vnd.mapbox-vector-tile"
    2 "image/png"
    3 "image/jpeg"
    4 "image/webp"
    5 "image/avif"
    "application/octet-stream"))

(defn- valid? [z x y]
  (and z x y (<= 0 z 30) (< -1 x (bit-shift-left 1 z)) (< -1 y (bit-shift-left 1 z))))

(defn handler [{:keys [::z/context path-params]}]
  (let [source (:tile-source context)
        [z x y] (map #(some-> (get path-params %) parse-long) [:z :x :y])]
    (if-not (and source (valid? z x y))
      (http/not-found)
      (let [{:keys [status bytes meta]} (tiles/tile source z x y)]
        (case status
          :ok {:status 200
               :headers (cond-> {"Content-Type" (content-type (:tile-type meta))
                                 "Cache-Control" "private, max-age=86400"}
                          (= 2 (:tile-compression meta)) (assoc "Content-Encoding" "gzip"))
               :body bytes}
          :absent {:status 204}
          (http/not-found))))))
