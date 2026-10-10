(ns sepal.app.basemap-test
  (:require [clojure.test :refer [deftest is testing]]
            [malli.core :as m]
            [sepal.app.basemap :as basemap]))

(deftest test-default
  (is (= {:mode :style-url :url "https://tiles.openfreemap.org/styles/liberty"}
         (basemap/with-default nil)))
  (is (m/validate basemap/Basemap basemap/default)))

(deftest test-client-settings
  (testing "a provider's style is passed through"
    (is (= {:mode "style-url" :styleUrl "https://example.org/style.json"}
           (basemap/client-settings {:mode :style-url :url "https://example.org/style.json"} "en"))))
  (testing "our style names the assets, the language and Protomaps' attribution"
    (let [settings (basemap/client-settings {:mode :pmtiles :url "https://tiles.example.org/planet.pmtiles"} "es_MX")]
      (is (= {:mode "pmtiles"
              :url "https://tiles.example.org/planet.pmtiles"
              :assetsUrl "https://protomaps.github.io/basemaps-assets"
              :lang "es"}
             (dissoc settings :attribution)))
      (is (re-find #"OpenStreetMap" (:attribution settings)))))
  (testing "the proxy points at this server's tiles"
    (is (= {:mode "proxy" :tilesUrl "/tiles/{z}/{x}/{y}" :maxZoom 15
            :assetsUrl "https://assets.example.org" :lang "en"}
           (dissoc (basemap/client-settings {:mode :proxy :upstream "/srv/planet.pmtiles"
                                             :cache-dir "/tmp/tiles"
                                             :assets-url "https://assets.example.org"}
                                            nil)
                   :attribution)))))
