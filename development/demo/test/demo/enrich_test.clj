(ns demo.enrich-test
  "Builds the fixture garden once and enriches it, with the S3 copy stubbed.
  The build day puts the fixture's anchor, 2026-11-01, 21 days back from the
  day before the build."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is use-fixtures]]
            [demo.build :as build]
            [demo.enrich :as enrich]
            [next.jdbc :as jdbc]
            [sepal.app.cli.system :as cli.system]
            [sepal.taxon.interface :as taxon.i])
  (:import [java.time LocalDate]))

(def ^:private fixture-dir "development/demo/test-fixture")

(def ^:private copies (atom []))

(def ^:private db-path (atom nil))

(def ^:private loaded (atom nil))

(defn- build-enriched [f]
  (fs/with-temp-dir [tmp {:prefix "demo-enrich"}]
    (reset! copies [])
    (let [enrich-fn (fn [db ctx]
                      (enrich/enrich! db (assoc ctx
                                                :sizes {"fixture.jpg" 1234}
                                                :copy-fn (fn [b from to]
                                                           (swap! copies conj [b from to])))))
          result (build/build! {:out (str tmp)
                                :data-dir fixture-dir
                                :today (LocalDate/parse "2026-11-23")
                                :import-wfo-fn (fn [_] 0)
                                :enrich-fn enrich-fn})]
      (reset! db-path (:db-path result))
      (reset! loaded (:loaded result))
      (f))))

(use-fixtures :once build-enriched)

(defn- query-db [path sql & params]
  (jdbc/execute! (jdbc/get-datasource {:dbtype "sqlite" :dbname path})
                 (into [sql] params)))

(defn- query [sql & params]
  (apply query-db @db-path sql params))

(defn- enrich-copy!
  "Enrich a copy of the built garden with `entries` as its enrich.edn, after
  `(before db)`. Returns the copy's path, or throws what enrich! threw."
  ([tmp entries] (enrich-copy! tmp entries (fn [_])))
  ([tmp entries before]
   (let [path (str (fs/path tmp "sepal.db"))
         data-dir (fs/path tmp "data")]
     (fs/copy @db-path path)
     (fs/create-dirs data-dir)
     (fs/copy (fs/path fixture-dir "photos.edn") data-dir)
     (spit (str (fs/path data-dir "enrich.edn")) (pr-str entries))
     (let [system (cli.system/start-system {:db-path path})]
       (try
         (let [db (cli.system/get-db system)]
           (before db)
           (enrich/enrich! db {:loaded @loaded
                               :data-dir (str data-dir)
                               :shift-days 21
                               :sizes {}
                               :copy-fn (fn [_ _ _])}))
         (finally
           (cli.system/stop-system system))))
     path)))

(deftest test-enrich-keys-media-under-the-demo-prefix
  (is (= [["sepal-media" "_demo-media/fixture.jpg" "demo/fixture.jpg"]] @copies))
  (is (= [{:media/s3_bucket "sepal-media"
           :media/s3_key "demo/fixture.jpg"
           :media/size_in_bytes 1234
           :media/media_type "image/jpeg"
           :media/created_at "2024-05-24 14:12:00"
           :media_link/resource_type "accession"}]
         (query "select m.s3_bucket, m.s3_key, m.size_in_bytes, m.media_type,
                        m.created_at, l.resource_type
                 from media m join media_link l on l.media_id = m.id"))))

(deftest test-enrich-shifts-its-event-times
  ;; Every event enrichment writes, at its entry's time moved 21 days.
  (is (= [["location/archived" "2025-01-31T12:00:00.000Z"]
          ["material/created" "2024-08-11T09:00:00.000Z"]
          ["media/created" "2024-05-24T14:12:00.000Z"]
          ["propagation/created" "2024-07-03T08:30:00.000Z"]
          ["taxon/updated" "2024-06-22T10:00:00.000Z"]]
         (mapv (juxt :activity/type :activity/created_at)
               (query "select type, created_at from activity
                       where type in ('location/archived', 'material/created',
                                      'media/created', 'propagation/created',
                                      'taxon/updated')
                         and created_at > '2024'
                       order by type")))))

(deftest test-enrich-shifts-propagation-dates
  (is (= [{:propagation/propagated_on "2024-07-03"
           :propagation/succeeded_on "2024-08-10"
           :propagation/created_at "2024-07-03 08:30:00"}]
         (query "select propagated_on, succeeded_on, created_at from propagation"))))

(deftest test-enrich-links-a-propagation-to-what-it-produced
  (is (= [{:material/code "2"
           :material/quantity 2
           :material/created_at "2024-08-11 09:00:00"
           :propagation/type "division"
           :accession/code "2019.0001"}]
         (query "select m.code, m.quantity, m.created_at, p.type, a.code
                 from material m
                 join propagation p on p.id = m.propagation_id
                 join accession a on a.id = p.parent_accession_id"))))

(deftest test-enrich-sets-parentage-by-table-and-by-wfo-id
  (is (= [{:taxon/name "Fixturia alba" :taxon_parentage/role "seed"}
          {:taxon/name "Fixturia rubra" :taxon_parentage/role "pollen"}]
         (query "select parent.name, p.role
                 from taxon_parentage p
                 join taxon t on t.id = p.taxon_id
                 join taxon parent on parent.id = p.parent_taxon_id
                 where t.name = 'Fixturia Rosy Dawn'
                 order by p.position"))))

(deftest test-enrich-archives-locations
  (is (= [{:location/status "archived"}]
         (query "select status from location where code = 'FRM'"))))

(defn- dated-strings
  "Every string under `x` that begins with a date."
  [x]
  (cond
    (map? x) (mapcat dated-strings (vals x))
    (sequential? x) (mapcat dated-strings x)
    (and (string? x) (re-find #"^\d{4}-\d{2}-\d{2}" x)) [x]
    :else []))

(deftest test-no-enrichment-is-later-than-the-anchor
  ;; The history ends on the anchor day, and the build moves that to the day
  ;; before it runs. A later entry would read as happening in the future.
  (doseq [dir [fixture-dir "development/demo/data"]
          :let [anchor (:anchor-date (edn/read-string (slurp (fs/file dir "dataset.edn"))))
                dates (dated-strings (edn/read-string (slurp (fs/file dir "enrich.edn"))))]]
    (is (seq dates))
    (doseq [d dates]
      (is (<= (compare (subs d 0 10) anchor) 0)
          (format "%s/enrich.edn: %s is after the anchor, %s" dir d anchor)))))

(deftest test-enrich-refuses-to-archive-a-location-holding-material
  ;; The archive route refuses it, dead material included, so the demo must
  ;; not hold one either.
  (fs/with-temp-dir [tmp {:prefix "demo-enrich"}]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Cannot archive Glasshouse 1 \(GH1\): 1 material"
                          (enrich-copy! tmp {:archive-locations [{:location ["location" "l1"]
                                                                  :by "demo@sepal.app"
                                                                  :at "2024-01-01 09:00:00"}]})))
    (is (= [{:location/status "active"}]
           (query-db (str (fs/path tmp "sepal.db"))
                     "select status from location where code = 'GH1'")))))

(defn- parentage-naming [parent]
  {:parentage [{:taxon ["taxon" "t4"]
                :parents [{:taxon parent}]
                :by "demo@sepal.app"
                :at "2024-06-01 10:00:00"}]})

(deftest test-enrich-refuses-a-wfo-id-no-taxon-carries
  (fs/with-temp-dir [tmp {:prefix "demo-enrich"}]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"0 taxa carry wfo-0000000099-2025-06"
                          (enrich-copy! tmp (parentage-naming [:wfo "wfo-0000000099-2025-06"]))))))

(deftest test-enrich-refuses-a-wfo-id-two-taxa-carry
  (fs/with-temp-dir [tmp {:prefix "demo-enrich"}]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"2 taxa carry wfo-0000000002-2025-06"
                          (enrich-copy! tmp
                                        (parentage-naming [:wfo "wfo-0000000002-2025-06"])
                                        (fn [db]
                                          (taxon.i/create! db {:name "Fixturia alba"
                                                               :rank :species
                                                               :wfo-taxon-id "wfo-0000000002-2025-06"})))))))

(deftest test-enrich-makes-an-accession-a-propagation-produced
  (fs/with-temp-dir [tmp {:prefix "demo-enrich"}]
    (let [path (enrich-copy!
                 tmp {:propagations
                      [{:data {:type :seed :status :complete
                               :propagated-on "2024-03-01" :succeeded-on "2024-05-20"}
                        :parent-accession ["accession" "a1"]
                        :by "demo@sepal.app"
                        :at "2024-03-01 09:00:00"
                        :produces {:accession {:code "2024.0099"
                                               :date-accessioned "2024-06-01"
                                               :by "demo@sepal.app"
                                               :at "2024-06-01 11:00:00"
                                               :material {:code "A"
                                                          :quantity 12
                                                          :location ["location" "l2"]
                                                          :by "demo@sepal.app"
                                                          :at "2024-06-08 10:00:00"}}}}]})]
      (is (= [{:accession/date_accessioned "2024-06-22"
               :accession/created_at "2024-06-22 11:00:00"
               :taxon/name "Fixturia"
               :material/code "A"
               :material/quantity 12
               :material/propagation_id nil
               :material/created_at "2024-06-29 10:00:00"}]
             (query-db path "select a.date_accessioned, a.created_at, t.name,
                                    m.code, m.quantity, m.propagation_id, m.created_at
                             from accession a
                             join propagation p on p.id = a.propagation_id
                             join taxon t on t.id = a.taxon_id
                             join material m on m.accession_id = a.id
                             where a.code = '2024.0099'")))
      (is (= [["accession/created" "2024-06-22T11:00:00.000Z"]
              ["material/created" "2024-06-29T10:00:00.000Z"]]
             (mapv (juxt :activity/type :activity/created_at)
                   (query-db path "select type, created_at from activity
                                   where created_at like '2024-06-2%'
                                     and type in ('accession/created', 'material/created')
                                   order by created_at")))))))
