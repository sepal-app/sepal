(ns demo.freeze-test
  "Builds the fixture garden, with the enrichment stubbed, and freezes it."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.test :refer [deftest is]]
            [demo.build :as build]
            [demo.enrich :as enrich]
            [demo.freeze :as freeze]
            [next.jdbc :as jdbc]
            [next.jdbc.result-set :as rs])
  (:import [java.time LocalDate]
           [java.util.zip ZipFile]))

(def ^:private fixture-dir "development/demo/test-fixture")

(defn- build-fixture! [out]
  (build/build! {:out (str out)
                 :data-dir fixture-dir
                 :today (LocalDate/parse "2026-11-22")
                 :import-wfo-fn (fn [_] 0)
                 :enrich-fn (fn [db ctx]
                              (enrich/enrich! db (assoc ctx
                                                        :sizes {"fixture.jpg" 1234}
                                                        :copy-fn (fn [_ _ _]))))}))

(defn- zip-entries [zip]
  (with-open [z (ZipFile. (str zip))]
    (set (map #(.getName %) (enumeration-seq (.entries z))))))

(defn- read-manifest [zip]
  (with-open [z (ZipFile. (str zip))]
    (edn/read-string (slurp (.getInputStream z (.getEntry z "manifest.edn"))))))

(defn- digest [path]
  (str (fs/size path) "-" (fs/last-modified-time path)))

(deftest test-freeze-writes-the-database-and-manifest
  (fs/with-temp-dir [tmp {:prefix "demo-freeze"}]
    (build-fixture! tmp)
    (let [zip (freeze/freeze! {:out (str tmp)
                               :data-dir fixture-dir
                               :media-bucket "sepal-media"})
          manifest (read-manifest zip)]
      (is (= #{"sepal.db" "manifest.edn"} (zip-entries zip)))
      (is (= ["fixture.jpg"] (map :file (:media manifest))))
      (is (= #{:file :source :sha256} (set (keys (first (:media manifest))))))
      (is (= {:slug "demo" :media-bucket "sepal-media" :media-key-prefix "demo/"}
             (select-keys manifest [:slug :media-bucket :media-key-prefix])))
      (is (re-matches #"\d{4}-\d{2}-\d{2}" (:built-on manifest)))
      (is (re-matches #"\d+" (:schema-version manifest))))))

(deftest test-freeze-leaves-the-database-alone
  (fs/with-temp-dir [tmp {:prefix "demo-freeze"}]
    (build-fixture! tmp)
    (let [db (str (fs/path tmp "sepal.db"))
          before (digest db)]
      (freeze/freeze! {:out (str tmp) :data-dir fixture-dir})
      (is (= before (digest db))))))

(deftest test-frozen-database-is-the-built-garden
  (fs/with-temp-dir [tmp {:prefix "demo-freeze"}]
    (build-fixture! tmp)
    (let [zip (freeze/freeze! {:out (str tmp) :data-dir fixture-dir})
          out (fs/path tmp "unzipped")]
      (fs/create-dirs out)
      (with-open [z (ZipFile. (str zip))]
        (fs/copy (.getInputStream z (.getEntry z "sepal.db")) (fs/path out "sepal.db")))
      (is (= {:n 2 :m 1}
             (first (jdbc/execute! (jdbc/get-datasource {:dbtype "sqlite"
                                                         :dbname (str (fs/path out "sepal.db"))})
                                   ["select (select count(*) from accession) as n,
                                            (select count(*) from media) as m"]
                                   {:builder-fn rs/as-unqualified-maps})))))))

(deftest test-freeze-refuses-a-media-row-it-cannot-place
  (fs/with-temp-dir [tmp {:prefix "demo-freeze"}]
    (build-fixture! tmp)
    (let [ds (jdbc/get-datasource {:dbtype "sqlite" :dbname (str (fs/path tmp "sepal.db"))})]
      (jdbc/execute! ds ["update media set s3_key = 'elsewhere/fixture.jpg'"])
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not under demo/"
                            (freeze/freeze! {:out (str tmp) :data-dir fixture-dir})))
      (jdbc/execute! ds ["update media set s3_key = 'demo/missing.jpg'"])
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"photos.edn has no missing.jpg"
                            (freeze/freeze! {:out (str tmp) :data-dir fixture-dir}))))))

(deftest test-freeze-needs-a-built-database
  (fs/with-temp-dir [tmp {:prefix "demo-freeze"}]
    (is (thrown? clojure.lang.ExceptionInfo
                 (freeze/freeze! {:out (str tmp) :data-dir fixture-dir})))))
