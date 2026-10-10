(ns sepal.database.spatial-ref-sys-test
  "The datum migration leaves a database that already has SpatiaLite's full
  table alone."
  (:require [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [clojure.test :refer [deftest is]]
            [next.jdbc :as jdbc]))

(def ^:private migration
  "database/migrations/20261010120000_spatial_ref_sys.sql")

(defn- spatialite-connection [path]
  (let [conn (jdbc/get-connection {:dbtype "sqlite" :dbname path :enable_load_extension true})
        dir (System/getenv "EXTENSIONS_LIBRARY_PATH")]
    (jdbc/execute! conn [(str "select load_extension('"
                              (if dir (str dir "/mod_spatialite") "mod_spatialite")
                              "')")])
    conn))

(deftest test-a-full-table-is-kept
  (fs/with-temp-dir [dir {}]
    (let [path (str (fs/path dir "full.db"))]
      (with-open [conn (spatialite-connection path)]
        (jdbc/execute! conn ["select InitSpatialMetaData(1)"]))
      (let [{:keys [exit err]} (shell/sh "sqlite3" "-bail" path
                                         :in (slurp (io/resource migration)))]
        (is (zero? exit) err))
      (with-open [conn (jdbc/get-connection {:dbtype "sqlite" :dbname path})]
        (is (< 9 (:n (jdbc/execute-one! conn ["select count(*) as n from spatial_ref_sys"])))
            "the full table, not nine rows")))))
