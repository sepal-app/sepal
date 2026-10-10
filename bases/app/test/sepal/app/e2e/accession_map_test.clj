(ns sepal.app.e2e.accession-map-test
  "E2E coverage for the accession list's map view."
  (:require [clojure.test :refer [deftest is testing]]
            [sepal.accession.interface :as acc.i]
            [sepal.app.e2e.playwright :as pw]
            [sepal.app.e2e.server :as server]
            [sepal.app.test.email :as test.email]
            [sepal.collection.interface :as coll.i]
            [sepal.taxon.interface :as taxon.i]
            [sepal.user.interface :as user.i]))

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
          (pw/navigate (str base-url "/accession/?q=MAP"))
          (pw/wait-for-selector "table.spl-table")

          (testing "the toggle switches to the map and keeps the search"
            (pw/click ".spl-segmented button:has-text(\"Map\")")
            (pw/wait-for-url #"view=map" 10000)
            (is (re-find #"q=MAP" (pw/get-url)))
            (pw/wait-for-selector "sepal-map[data-feature-count=\"1\"]" 30000)
            (is (= "1 of 2 results have coordinates" (pw/text-content ".spl-map-status"))))

          (testing "clicking a point opens the side panel"
            (let [[x y] (pw/evaluate (str "document.querySelector('sepal-map').handle.then(h => {"
                                          " const p = h.map.project([-88.77, 17.25]);"
                                          " const r = h.map.getCanvas().getBoundingClientRect();"
                                          " return [r.left + p.x, r.top + p.y] })"))]
              (pw/click-at x y)
              (pw/wait-for-selector "#preview-panel-content >> text=MAP.0001" 10000)))

          (testing "a search narrows the points without rebuilding the map"
            (pw/evaluate "window.__map = document.querySelector('sepal-map')")
            (pw/fill "#q" "")
            (pw/type-text "#q" "MAP.0002")
            (pw/wait-for-selector "sepal-map[data-feature-count=\"0\"]" 10000)
            (is (true? (pw/evaluate "window.__map === document.querySelector('sepal-map')")))))))))
