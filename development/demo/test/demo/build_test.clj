(ns demo.build-test
  "Builds the fixture garden into a temporary directory. The plant list is
  stubbed out: the fixture names its taxon by table, so it needs none, and the
  real list is a 35 MB download."
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [demo.build :as build]
            [next.jdbc :as jdbc])
  (:import [java.time LocalDate]))

(def ^:private fixture-dir "development/demo/test-fixture")

(def ^:private fixture-accession-count 2)

(defn- build-fixture!
  "Enrichment is left out: by default it uploads to S3, and
  demo.enrich-test covers it."
  [out]
  (build/build! {:out (str out)
                 :data-dir fixture-dir
                 :today (LocalDate/parse "2026-11-22")
                 :import-wfo-fn (fn [_] 0)
                 :enrich-fn (fn [_db _ctx])}))

(defn- query [db-path sql]
  (jdbc/execute! (jdbc/get-datasource {:dbtype "sqlite" :dbname db-path})
                 [sql]))

(defn- count-rows
  ([db-path table] (count-rows db-path table nil))
  ([db-path table where]
   (:n (first (query db-path (str "select count(*) as n from \"" table "\""
                                  (when where (str " where " where))))))))

(defn- latest-activity-date [db-path]
  (subs (:d (first (query db-path "select max(created_at) as d from activity")))
        0 10))

(defn- user-by-email [db-path email]
  (first (jdbc/execute! (jdbc/get-datasource {:dbtype "sqlite" :dbname db-path})
                        ["select * from user where email = ?" email])))

(defn- row-counts
  "Rows per ordinary table. Virtual tables are left out: counting some of them
  needs the extension that defines them."
  [db-path]
  (into (sorted-map)
        (for [{:sqlite_master/keys [name]}
              (query db-path "select name from sqlite_master
                              where type = 'table'
                                and name not like 'sqlite_%'
                                and sql not like 'CREATE VIRTUAL%'")]
          [name (count-rows db-path name)])))

(defn- activity-timeline [db-path]
  (mapv (juxt :activity/type :activity/created_at)
        (query db-path "select type, created_at from activity
                        order by created_at, type")))

(deftest test-build-loads-the-fixture
  (fs/with-temp-dir [tmp {:prefix "demo-build"}]
    (let [{:keys [db-path loaded]} (build-fixture! tmp)]
      (is (= fixture-accession-count (count-rows db-path "accession")))
      (is (contains? loaded ["accession" "a1"]))
      (is (zero? (count-rows db-path "activity" "type = 'import/completed'")))
      ;; The fixture's anchor is 2026-11-01 and its newest event is on it. The
      ;; history ends the day before the build, 20 days on.
      (is (= "2026-11-21" (latest-activity-date db-path)))
      (is (= {:accession/date_received "2019-03-21"
              :accession/created_at "2019-03-25 09:00:00"}
             (first (query db-path "select date_received, created_at
                                    from accession where code = '2019.0001'"))))
      (is (= {:observation/observed_on "2026-11-09"
              :observation/next_check_on "2027-02-09"}
             (first (query db-path "select observed_on, next_check_on
                                    from observation"))))
      ;; Shared, so no visitor can change its password, email or role and
      ;; shut the others out.
      (is (= {:user/role "admin" :user/shared 1}
             (select-keys (user-by-email db-path "demo@sepal.app") [:user/role :user/shared]))))))

(deftest test-build-leaves-the-input-directory-clean
  (fs/with-temp-dir [tmp {:prefix "demo-build"}]
    (build-fixture! tmp)
    (is (not (fs/exists? (fs/path fixture-dir "import" "loaded.json"))))))

(deftest test-build-refuses-an-existing-database
  (fs/with-temp-dir [tmp {:prefix "demo-build"}]
    (build-fixture! tmp)
    (is (thrown? clojure.lang.ExceptionInfo (build-fixture! tmp)))))

(deftest test-build-refuses-to-overwrite-its-dataset
  ;; The shifted copy replaces out/import, so an --out holding the dataset
  ;; would delete the dataset it was about to read.
  (fs/with-temp-dir [tmp {:prefix "demo-build"}]
    (fs/copy-tree fixture-dir tmp)
    (let [before (set (map str (fs/glob tmp "**")))]
      (is (thrown? clojure.lang.ExceptionInfo
                   (build/build! {:out (str tmp)
                                  :data-dir (str tmp)
                                  :today (LocalDate/parse "2026-11-22")
                                  :import-wfo-fn (fn [_] 0)})))
      (is (= before (set (map str (fs/glob tmp "**"))))))))

(deftest test-build-is-repeatable
  ;; Two builds with the same :today into two directories. Ids and password
  ;; hashes may differ; the garden may not.
  (fs/with-temp-dir [dir-a {:prefix "demo-build"}]
    (fs/with-temp-dir [dir-b {:prefix "demo-build"}]
      (let [a (:db-path (build-fixture! dir-a))
            b (:db-path (build-fixture! dir-b))]
        (is (= (row-counts a) (row-counts b)))
        (is (= (activity-timeline a) (activity-timeline b)))))))
