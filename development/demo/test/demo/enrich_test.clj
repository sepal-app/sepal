(ns demo.enrich-test
  "Builds the fixture garden once and enriches it, with the S3 copy stubbed.
  The build day puts the fixture's anchor, 2026-11-01, 21 days back from the
  day before the build."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is use-fixtures]]
            [demo.build :as build]
            [demo.enrich :as enrich]
            [next.jdbc :as jdbc])
  (:import [java.time LocalDate]))

(def ^:private fixture-dir "development/demo/test-fixture")

(def ^:private copies (atom []))

(def ^:private db-path (atom nil))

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
      (f))))

(use-fixtures :once build-enriched)

(defn- query [sql & params]
  (jdbc/execute! (jdbc/get-datasource {:dbtype "sqlite" :dbname @db-path})
                 (into [sql] params)))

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
