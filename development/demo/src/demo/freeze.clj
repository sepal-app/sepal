(ns demo.freeze
  "Freeze the built demo garden into the snapshot the dispatcher restores.

      clojure -M:dev:demo freeze --out development/demo/out

  The zip holds `sepal.db` and `manifest.edn`, and no photos: each media row
  names an object under `demo/` in the media bucket, and the dispatcher copies
  those from the baseline `demo.photos` staged, using the manifest's `:media`."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [demo.enrich :as enrich]
            [demo.photos :as photos]
            [next.jdbc :as jdbc]
            [sepal.database.interface :as db.i])
  (:import [java.io FileOutputStream]
           [java.nio.file Files]
           [java.time LocalDate ZoneOffset]
           [java.util.zip ZipEntry ZipOutputStream]))

(def snapshot-name "demo-snapshot.zip")

(defn- media-keys
  "The S3 key of every media row in the database at `db-path`."
  [db-path]
  (with-open [conn (jdbc/get-connection {:dbtype "sqlite" :dbname db-path})]
    (mapv :media/s3_key (jdbc/execute! conn ["select s3_key from media order by s3_key"]))))

(defn- media-entries
  "The `photos.edn` entries, as `{:file :source :sha256}`, that the media rows
  in `keys` use. A key that is not under the demo prefix, or names a file
  `photos.edn` lacks, cannot be restored, so it is an error."
  [keys photos]
  (let [by-file (into {} (map (juxt :file identity)) photos)
        prefix enrich/media-key-prefix
        files (for [k keys]
                (if (str/starts-with? k prefix)
                  (subs k (count prefix))
                  (throw (ex-info (format "Media key %s is not under %s" k prefix)
                                  {:s3-key k}))))]
    (mapv (fn [file]
            (let [photo (or (by-file file)
                            (throw (ex-info (format "photos.edn has no %s, which a media row uses" file)
                                            {:file file})))]
              (select-keys photo [:file :source :sha256])))
          (sort (distinct files)))))

(defn- write-zip! [zip-path entries]
  (with-open [out (ZipOutputStream. (FileOutputStream. (str zip-path)))]
    (doseq [[name file] entries]
      (.putNextEntry out (ZipEntry. ^String name))
      (Files/copy (fs/path file) out)
      (.closeEntry out))))

(defn freeze!
  "Write `out/demo-snapshot.zip` from `out/sepal.db`, returning its path.

  `:data-dir` is the dataset the garden was built from, for `photos.edn`.
  The database is never written to: a consistent copy is taken with
  `VACUUM INTO` over a read-only connection, and the zip holds that copy."
  [{:keys [out data-dir media-bucket today]
    :or {data-dir "development/demo/data"
         media-bucket photos/default-bucket}}]
  (let [db-path (str (fs/path out "sepal.db"))
        zip-path (str (fs/path out snapshot-name))]
    (when-not (fs/exists? db-path)
      (throw (ex-info (format "No database at %s; build first" db-path)
                      {:db-path db-path})))
    (fs/with-temp-dir [tmp {:prefix "demo-freeze"}]
      (let [copy (str (fs/path tmp "sepal.db"))
            manifest-file (str (fs/path tmp "manifest.edn"))]
        (with-open [conn (jdbc/get-connection
                          {:dbtype "sqlite" :dbname db-path :open_mode 1})]
          (jdbc/execute! conn [(str "VACUUM INTO '" (str/replace copy "'" "''") "'")]))
        (spit manifest-file
              (pr-str {:slug "demo"
                       :media-bucket media-bucket
                       :media-key-prefix enrich/media-key-prefix
                       :schema-version (db.i/schema-version {:db-path copy})
                       :built-on (str (or today (LocalDate/now ZoneOffset/UTC)))
                       :media (media-entries (media-keys copy)
                                             (photos/read-photos data-dir))}))
        (fs/delete-if-exists zip-path)
        (write-zip! zip-path [["sepal.db" copy] ["manifest.edn" manifest-file]])
        zip-path))))
