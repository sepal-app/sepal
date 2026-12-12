(ns sepal.app.e2e.accession-map-test
  "E2E coverage for the accession list's map view."
  (:require [clojure.test :refer [deftest is testing]]
            [sepal.accession.interface :as acc.i]
            [sepal.app.e2e.playwright :as pw]
            [sepal.app.e2e.server :as server]
            [sepal.app.json :as json]
            [sepal.app.test.email :as test.email]
            [sepal.collection.interface :as coll.i]
            [sepal.taxon.interface :as taxon.i]
            [sepal.user.interface :as user.i]))

(def ^:private style
  "A basemap style with an area, a road and a label, standing in for
  OpenFreeMap's."
  {:version 8
   :glyphs "https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf"
   :sources {:land {:type "geojson"
                    :data {:type "Polygon"
                           :coordinates [[[-90 16] [-87 16] [-87 19] [-90 19] [-90 16]]]}}
             :road {:type "geojson"
                    :data {:type "LineString" :coordinates [[-89 17.25] [-88 17.25]]}}}
   :layers [{:id "background" :type "background" :paint {:background-color "#eee"}}
            {:id "land" :type "fill" :source "land" :paint {:fill-color "#cdc"}}
            {:id "road" :type "line" :source "road" :paint {:line-color "#fff"}}
            {:id "place" :type "symbol" :source "road"
             :layout {:text-field "Road" :text-font ["Noto Sans Bold"]}}]})

(deftest ^:e2e accession-map
  (server/with-server
    (fn [started]
      (let [base-url (server/server-url started)
            db (server/db started)
            email (test.email/unique)
            password "TestPassword123!"
            taxon (taxon.i/create! db {:name "Quercus alba" :rank "species"})
            located (acc.i/create! db {:code "MAP.0001" :taxon-id (:taxon/id taxon)})]
        (coll.i/create! db {:accession-id (:accession/id located)
                            :geo-coordinates {:lat 17.25 :lng -88.77 :srid 4326}
                            :geo-uncertainty 500})
        (acc.i/create! db {:code "MAP.0002" :taxon-id (:taxon/id taxon)})
        (user.i/create! db {:email email :password password :role :reader})
        (pw/with-browser
          (pw/navigate (str base-url "/login"))
          (pw/wait-for-selector "input[name=\"email\"]" 10000)
          (pw/fill "input[name=\"email\"]" email)
          (pw/fill "input[name=\"password\"]" password)
          (pw/click "button:has-text(\"Login\")")
          (pw/wait-for-url #"/activity" 60000)
          (pw/route-json "https://tiles.openfreemap.org/styles/liberty" (json/write-str style))
          (pw/navigate (str base-url "/accession/?q=MAP"))
          (pw/wait-for-selector "table.spl-table")

          (testing "the toggle switches to the map and keeps the search"
            (pw/click ".spl-segmented button:has-text(\"Map\")")
            (pw/wait-for-url #"view=map" 10000)
            (is (re-find #"q=MAP" (pw/get-url)))
            (pw/wait-for-selector "sepal-map[data-feature-count=\"1\"]" 30000)
            (is (= "1 of 2 results have coordinates" (pw/text-content ".spl-map-status"))))

          (testing "clicking a point opens the side panel"
            ;; The feature count is set before MapLibre has drawn the point.
            (pw/evaluate "document.querySelector('sepal-map').handle.then(h => { window.__handle = h })")
            (pw/wait-for-function (str "window.__handle.map.queryRenderedFeatures("
                                       " window.__handle.map.project([-88.77, 17.25]),"
                                       " {layers: ['points']}).length > 0")
                                  10000)
            (let [[x y] (pw/evaluate (str "document.querySelector('sepal-map').handle.then(h => {"
                                          " const p = h.map.project([-88.77, 17.25]);"
                                          " const r = h.map.getCanvas().getBoundingClientRect();"
                                          " return [r.left + p.x, r.top + p.y] })"))]
              (pw/click-at x y)
              (pw/wait-for-selector "#preview-panel-content >> text=MAP.0001" 10000)))

          (testing "the points are labelled with their codes in the basemap's font"
            (is (= [["get" "code"] ["Noto Sans Bold"]]
                   (pw/evaluate (str "document.querySelector('sepal-map').handle.then(h => ["
                                     " h.map.getLayoutProperty('labels', 'text-field'),"
                                     " h.map.getLayoutProperty('labels', 'text-font')])")))))

          (testing "Satellite shows imagery under the basemap's lines and labels, and Map restores it"
            ;; The visibility of the satellite layer and the basemap's area, road and label.
            (let [state (str "document.querySelector('sepal-map').handle.then(h =>"
                             " ['satellite', 'background', 'land', 'road', 'place'].map(id =>"
                             "   h.map.getLayoutProperty(id, 'visibility') ?? 'visible'))")
                  satellite "button.spl-map-basemap[aria-label=Satellite]"]
              (is (= ["none" "visible" "visible" "visible" "visible"] (pw/evaluate state)))
              (pw/click satellite)
              (is (= "true" (pw/evaluate (str "document.querySelector('" satellite "').ariaPressed"))))
              (is (= ["visible" "none" "none" "visible" "visible"] (pw/evaluate state)))
              (pw/click "button.spl-map-basemap[aria-label=Map]")
              (is (= ["none" "visible" "visible" "visible" "visible"] (pw/evaluate state)))))

          (testing "a search narrows the points without rebuilding the map"
            (pw/evaluate "window.__map = document.querySelector('sepal-map')")
            (pw/fill "#q" "")
            (pw/type-text "#q" "MAP.0002")
            (pw/wait-for-selector "sepal-map[data-feature-count=\"0\"]" 10000)
            (is (true? (pw/evaluate "window.__map === document.querySelector('sepal-map')")))))))))
