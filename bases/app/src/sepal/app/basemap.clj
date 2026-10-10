(ns sepal.app.basemap
  "Where the map's background comes from: a provider's style, a PMTiles file
  the browser reads itself, or tiles this server proxies and caches. Chosen by
  the operator; a garden admin cannot change it."
  (:require [clojure.string :as str]))

(def default-style-url "https://tiles.openfreemap.org/styles/liberty")

(def default-assets-url
  "Glyphs and sprites for the Protomaps style."
  "https://protomaps.github.io/basemaps-assets")

(def tiles-path "/tiles/{z}/{x}/{y}")

(def ^:private max-zoom
  "Protomaps basemap builds stop at zoom 15; the map overzooms past it."
  15)

(def ^:private attribution
  "<a href=\"https://protomaps.com\">Protomaps</a> © <a href=\"https://openstreetmap.org/copyright\">OpenStreetMap</a>")

(def Basemap
  [:multi {:dispatch :mode}
   [:style-url [:map {:closed true}
                [:mode [:= :style-url]]
                [:url [:string {:min 1}]]]]
   [:pmtiles [:map {:closed true}
              [:mode [:= :pmtiles]]
              [:url [:string {:min 1}]]
              [:assets-url {:optional true} [:string {:min 1}]]]]
   [:proxy [:map {:closed true}
            [:mode [:= :proxy]]
            [:upstream [:string {:min 1}]]
            [:cache-dir [:string {:min 1}]]
            [:assets-url {:optional true} [:string {:min 1}]]]]])

(def default {:mode :style-url :url default-style-url})

(defn with-default [basemap]
  (or basemap default))

(defn- language
  "The language part of a locale such as es_MX, for place names."
  [locale]
  (or (some-> locale (str/split #"[_-]") first str/lower-case not-empty) "en"))

(defn client-settings
  "What the map script builds its style from, ready for JSON."
  [{:keys [mode url assets-url] :as basemap} locale]
  (let [ours {:assetsUrl (or assets-url default-assets-url)
              :lang (language locale)
              :attribution attribution}]
    (case mode
      :style-url {:mode "style-url" :styleUrl url}
      :pmtiles (merge {:mode "pmtiles" :url url} ours)
      :proxy (merge {:mode "proxy" :tilesUrl tiles-path :maxZoom max-zoom} ours)
      (throw (ex-info "Unknown basemap mode" {:basemap basemap})))))
