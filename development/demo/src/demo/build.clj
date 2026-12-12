(ns demo.build
  "Build the fictional garden behind the public demo into a new database.

      clojure -M:dev:demo build --out development/demo/out [--today YYYY-MM-DD]
      clojure -M:dev:demo freeze --out development/demo/out

  The dataset is a directory in the import format `doc/import-format.md`
  describes, plus a `dataset.edn` naming the day its history is written to end
  on. The build loads it the way any import is loaded, with its dates shifted so
  that history ends on the day before the build. Times of day are kept, so an
  event late on the anchor day still cannot be later than the build itself."
  (:require [babashka.fs :as fs]
            [clojure.data.json :as json]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.tools.cli :as cli]
            [demo.dates :as dates]
            [demo.enrich :as enrich]
            [demo.freeze :as freeze]
            [demo.photos :as photos]
            [next.jdbc :as jdbc]
            [sepal.app.cli.load-import :as load-import]
            [sepal.app.cli.system :as cli.system]
            [sepal.app.instance :as instance]
            [sepal.app.routes.setup.shared :as setup.shared]
            [sepal.database.interface :as db.i]
            [sepal.user.interface :as user.i])
  (:import [java.time LocalDate ZoneOffset]
           [java.time.temporal ChronoUnit]))

(def demo-login
  "The account a visitor signs in with, created as a shared admin so that no
  visitor can change its password, email or role. It is also the actor the
  import names."
  {:email "demo@sepal.app" :password "sepaldemo"})

(def default-data-dir "development/demo/data")

(defn- import-plant-list!
  "Import the WFO plant list over `conn`, returning the number of taxa.

  One connection rather than a pool, because the import runs ATTACH and the
  insert that reads from it as separate statements, and ATTACH is
  per-connection. `import-wfo-taxonomy!` reports failure as a value, so it is
  thrown here: a demo with no taxa is not a demo."
  [conn]
  (let [{:keys [error taxa-count message]} (setup.shared/import-wfo-taxonomy! conn)]
    (when error
      (throw (ex-info (str "Could not import the plant list: " error) {})))
    (println message)
    taxa-count))

(defn- shift-days
  "Days from the dataset's anchor to the day before `today`."
  [data-dir ^LocalDate today]
  (let [{:keys [anchor-date]} (edn/read-string (slurp (fs/file data-dir "dataset.edn")))]
    (.between ChronoUnit/DAYS (LocalDate/parse anchor-date) (.minusDays today 1))))

(defn- write-shifted-import!
  "Copy `data-dir/import` to `to` with every date moved by `days`.

  A copy rather than an edit in place, which also keeps the repository clean:
  `load-import!` writes `loaded.json` into the directory it reads."
  [data-dir to days]
  (fs/delete-tree to)
  (fs/create-dirs to)
  (doseq [file (sort (fs/glob (fs/path data-dir "import") "*.json"))
          :let [table (fs/strip-ext (fs/file-name file))
                records (json/read-str (slurp (fs/file file)))]]
    (spit (fs/file to (fs/file-name file))
          (json/write-str (dates/shift-records table records days)))))

(defn- read-loaded
  "`loaded.json` as `{[table source-id] sepal-id}`."
  [dir]
  (into {}
        (for [[table ids] (json/read-str (slurp (fs/file dir "loaded.json")))
              [source-id sepal-id] ids]
          [[table source-id] sepal-id])))

(defn- finalize!
  "Leave the garden as a visitor should first see it: no record of the import,
  the setup wizard done, and the file compacted."
  [db]
  (db.i/execute-one! db {:delete-from :activity
                         :where [:= :type "import/completed"]})
  (setup.shared/complete-setup! db)
  (jdbc/execute! db ["VACUUM"]))

(defn- enrich-with-photos
  "The default `:enrich-fn`: stage the dataset's photos in the media bucket,
  downloading them into `out/photos/`, then enrich the garden."
  [out]
  (fn [db {:keys [data-dir] :as ctx}]
    (let [sizes (photos/stage! {:photos (photos/read-photos data-dir)
                                :cache-dir (str (fs/path out "photos"))})]
      (enrich/enrich! db (assoc ctx :sizes sizes)))))

(defn build!
  "Build the demo garden at `out/sepal.db`. Returns
  `{:db-path s :loaded {[table source-id] sepal-id} :shift-days n}`.

  `:import-wfo-fn` takes one connection and loads the plant list. `:enrich-fn`
  is called as `(enrich-fn db {:loaded :data-dir :shift-days})` after the load,
  to add what the import format cannot carry. The default stages the photos in
  S3 and runs `demo.enrich/enrich!`."
  [{:keys [out data-dir today import-wfo-fn enrich-fn]
    :or {data-dir default-data-dir
         import-wfo-fn import-plant-list!}}]
  (let [db-path (str (fs/path out "sepal.db"))
        import-dir (str (fs/path out "import"))
        today (or today (LocalDate/now ZoneOffset/UTC))
        enrich-fn (or enrich-fn (enrich-with-photos out))]
    (when (fs/exists? db-path)
      (throw (ex-info (format "A database already exists at %s" db-path)
                      {:db-path db-path})))
    ;; The shifted copy replaces out/import, so that must not be the dataset.
    (when (= (fs/canonicalize import-dir)
             (fs/canonicalize (fs/path data-dir "import")))
      (throw (ex-info (format "--out %s would overwrite the dataset it reads" out)
                      {:out out :data-dir data-dir})))
    ;; Read before the plant list downloads, so a bad dataset fails at once.
    (let [days (shift-days data-dir today)]
      (instance/provision! {:db-path db-path})
      (let [system (cli.system/start-system {:db-path db-path})]
        (try
          (with-open [conn (jdbc/get-connection (::cli.system/datasource system))]
            (import-wfo-fn conn))
          (let [db (cli.system/get-db system)]
            (write-shifted-import! data-dir import-dir days)
            (user.i/create! db (assoc demo-login :role :admin :status :active :shared true))
            (when-not (zero? (load-import/load-import! db {:dir import-dir
                                                           :actor (:email demo-login)}))
              (throw (ex-info "The import failed; see the report above"
                              {:dir import-dir})))
            (let [loaded (read-loaded import-dir)]
              (enrich-fn db {:loaded loaded :data-dir data-dir :shift-days days})
              (finalize! db)
              {:db-path db-path :loaded loaded :shift-days days}))
          (finally
            (cli.system/stop-system system)))))))

(def ^:private cli-options
  [[nil "--out DIR" "Directory to build into (required)"]
   [nil "--data-dir DIR" "The dataset to load" :default default-data-dir]
   [nil "--today YYYY-MM-DD" "The build day; the history ends the day before (default: today, UTC)"
    :parse-fn #(LocalDate/parse %)]
   ["-h" "--help"]])

(defn- usage [summary]
  (str/join \newline ["Usage: clojure -M:dev:demo build|freeze --out DIR [options]"
                      ""
                      "build makes DIR/sepal.db; freeze packs it into DIR/demo-snapshot.zip."
                      ""
                      summary]))

(defn -main [& args]
  (let [[command & args] args
        {:keys [options errors summary]} (cli/parse-opts args cli-options)]
    (cond
      (or (not (#{"build" "freeze"} command)) (:help options))
      (do (println (usage summary))
          (System/exit (if (:help options) 0 1)))

      (or errors (not (:out options)))
      (do (println (str/join \newline (or errors ["--out is required"])))
          (println (usage summary))
          (System/exit 1))

      (= "freeze" command)
      (do (println (format "Wrote %s" (freeze/freeze! options)))
          (shutdown-agents))

      :else
      (let [{:keys [db-path shift-days]} (build! options)]
        (println (format "Built %s, its dates shifted by %d days" db-path shift-days))
        (shutdown-agents)))))
