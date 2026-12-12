(ns demo.enrich
  "What the import format cannot carry, added to a loaded demo garden: photos,
  hybrid parentage, propagations with what they produced, and archived
  locations.

  `enrich.edn` in the dataset lists them. Each entry names records by import
  source id, `[\"accession\" \"a12\"]`, or a taxon by WFO id,
  `[:wfo \"wfo-0000401408-2025-06\"]`. It names its actor by email and gives the
  time it happened as `:at`, written against the dataset's anchor day like
  every other date in it and shifted by the same days.

  Each entry goes through the component interfaces and is followed by the
  activity event the matching route writes, dated at `:at`. The rows it creates
  get the same time as their `created_at`, as the import gives its own."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [demo.dates :as dates]
            [demo.photos :as photos]
            [reitit.core :as reitit]
            [sepal.accession.interface :as accession.i]
            [sepal.accession.interface.activity :as accession.activity]
            [sepal.activity.interface :as activity.i]
            [sepal.app.routes.location.archive :as archive]
            [sepal.app.routes.media.link-info :as link-info]
            [sepal.app.server :as server]
            [sepal.database.interface :as db.i]
            [sepal.error.interface :as error.i]
            [sepal.location.interface :as location.i]
            [sepal.location.interface.activity :as location.activity]
            [sepal.material.interface :as material.i]
            [sepal.material.interface.activity :as material.activity]
            [sepal.media.interface :as media.i]
            [sepal.media.interface.activity :as media.activity]
            [sepal.propagation.interface :as propagation.i]
            [sepal.propagation.interface.activity :as propagation.activity]
            [sepal.settings.interface :as settings.i]
            [sepal.taxon.interface :as taxon.i]
            [sepal.taxon.interface.activity :as taxon.activity]
            [sepal.user.interface :as user.i]
            [zodiac.core :as z])
  (:import [java.time LocalDateTime ZoneOffset]))

(def media-key-prefix
  "Where the demo garden's media rows point. A garden's key prefix is its slug
  and a slash, and the demo's slug is `demo`."
  "demo/")

(def ^:private date-keys
  "The keys in an entry's record data that hold a date, shifted with the rest
  of the dataset."
  #{:propagated-on :succeeded-on :date-received :date-accessioned})

;;; ---------------------------------------------------------------------------
;;; Names and times
;;; ---------------------------------------------------------------------------

(defn- resolve-id
  "The Sepal id of `ref`: `[table source-id]` as the import loaded it, or
  `[:wfo id]` for a taxon. A WFO id carried by no taxon or by two is refused
  rather than guessed at, as the import refuses it."
  [{:keys [db loaded]} ref]
  (if (= :wfo (first ref))
    (let [matches (taxon.i/list-by-wfo-taxon-id db (second ref))]
      (if (= 1 (count matches))
        (:taxon/id (first matches))
        (throw (ex-info (format "%d taxa carry %s" (count matches) (second ref))
                        {:ref ref}))))
    (or (get loaded ref)
        (throw (ex-info (format "The import loaded no %s" (pr-str ref))
                        {:ref ref})))))

(defn- resource-type
  "The record type `ref` names, as a media link writes it."
  [ref]
  (if (= :wfo (first ref)) "taxon" (first ref)))

(defn- user-id [{:keys [db]} email]
  (or (:user/id (user.i/get-by-email db email))
      (throw (ex-info (format "No user has the address %s" email) {:email email}))))

(defn- shifted
  "`at`, '2024-05-03 14:12:00' against the anchor, as the shifted time the
  `created_at` columns hold. Parsed only to refuse a time in another shape."
  [{:keys [days]} at]
  (let [at (dates/shift-time at days)]
    (LocalDateTime/parse (.replace ^String at " " "T"))
    at))

(defn- instant [env at]
  (-> (LocalDateTime/parse (.replace ^String (shifted env at) " " "T"))
      (.toInstant ZoneOffset/UTC)))

(defn- shift-dates [{:keys [days]} data]
  (reduce (fn [data k]
            (if (some? (get data k))
              (update data k dates/shift-time days)
              data))
          data date-keys))

(defn- stamp!
  "Set `created_at` on the row the entry made. The create specs are closed and
  accept no timestamp, so this is SQL, as the import's own restore is."
  [{:keys [db] :as env} table id at]
  (db.i/execute-one! db {:update table
                         :set {:created_at (shifted env at)}
                         :where [:= :id id]}))

(defn- event!
  "The activity event a route writes, dated at `at`."
  [{:keys [db] :as env} {:keys [type by at resource-type resource-id data]}]
  (activity.i/create! db {:type type
                          :created-at (instant env at)
                          :created-by (user-id env by)
                          :resource-type resource-type
                          :resource-id resource-id
                          :data data}))

;;; ---------------------------------------------------------------------------
;;; Entries
;;; ---------------------------------------------------------------------------

(defn- archive-location!
  "As the location archive route does it, refusing what the route refuses: a
  location still holding material, dead or alive, or holding an active
  location."
  [{:keys [db] :as env} {:keys [location by at]}]
  (let [current (location.i/get-by-id db (resolve-id env location))
        blocked (archive/blockers db current)
        _ (when (seq blocked)
            (throw (ex-info (format "Cannot archive %s (%s): %s"
                                    (:location/name current)
                                    (:location/code current)
                                    (str/join ", " (map (fn [{:keys [reason] n :count}]
                                                          (str n " " (name reason)))
                                                        blocked)))
                            {:location location :blockers blocked})))
        updated (location.i/set-status! db (:location/id current) :archived)]
    (event! env {:type location.activity/archived
                 :by by
                 :at at
                 :resource-type :location
                 :resource-id (:location/id updated)
                 :data {:location-name (:location/name updated)
                        :location-code (:location/code updated)}})))

(defn- set-parentage!
  "As an edit of the taxon's name form does it."
  [{:keys [db] :as env} {:keys [taxon parents by at]}]
  (let [taxon-id (resolve-id env taxon)]
    (taxon.i/set-parentage! db taxon-id
                            (mapv (fn [{:keys [taxon role]}]
                                    (cond-> {:parent-taxon-id (resolve-id env taxon)}
                                      role (assoc :role role)))
                                  parents)
                            :created-by (user-id env by))
    (db.i/execute-one! db {:update :taxon_parentage
                           :set {:created_at (shifted env at)}
                           :where [:= :taxon_id taxon-id]})
    (let [taxon (taxon.i/get-by-id db taxon-id)]
      (event! env {:type taxon.activity/updated
                   :by by
                   :at at
                   :resource-type :taxon
                   :resource-id taxon-id
                   :data {:taxon-name (:taxon/name taxon)
                          :taxon-author (:taxon/author taxon)
                          :taxon-rank (:taxon/rank taxon)}}))))

(defn- add-material!
  "New material under `accession-id`, with the `material/created` event the
  material form and the propagation's product route both write. `ids` are
  the accession and, for a propagation's product, the propagation."
  [{:keys [db] :as env} ids {:keys [location by at] :as fields}]
  (let [material (material.i/create!
                   db (merge {:type :plant :status :alive}
                             (dissoc fields :location :by :at)
                             ids
                             {:location-id (resolve-id env location)}))]
    (event! env {:type material.activity/created
                 :by by
                 :at at
                 :resource-type :material
                 :resource-id (:material/id material)
                 :data {:material-code (:material/code material)
                        :accession-id (:material/accession-id material)
                        :location-id (:material/location-id material)}})
    (stamp! env :material (:material/id material) at)))

(defn- add-accession!
  "A new accession of the parent's taxon, as the propagation's product route
  makes it. `:material` is planted under it afterwards, as the material form
  would add it."
  [{:keys [db] :as env} propagation {:keys [by at material] :as fields}]
  (let [parent (accession.i/get-by-id db (:propagation/parent-accession-id propagation))
        accession (accession.i/create!
                    db (merge (shift-dates env (dissoc fields :by :at :material))
                              {:taxon-id (:accession/taxon-id parent)
                               :propagation-id (:propagation/id propagation)}))]
    (event! env {:type accession.activity/created
                 :by by
                 :at at
                 :resource-type :accession
                 :resource-id (:accession/id accession)
                 :data {:accession-code (:accession/code accession)
                        :taxon-id (:accession/taxon-id accession)}})
    (stamp! env :accession (:accession/id accession) at)
    (when material
      (add-material! env {:accession-id (:accession/id accession)} material))))

(defn- add-propagation!
  "As the new propagation form does it, then what it produced. The parent
  accession may be left out when a parent plant names it."
  [{:keys [db] :as env} {:keys [data parent-accession parent-material location
                                by at produces]}]
  (let [material-id (some->> parent-material (resolve-id env))
        accession-id (if parent-accession
                       (resolve-id env parent-accession)
                       (:material/accession-id (material.i/get-by-id db material-id)))
        propagation (propagation.i/create!
                      db (cond-> (assoc (shift-dates env data)
                                        :parent-accession-id accession-id
                                        :created-by (user-id env by))
                           material-id (assoc :parent-material-id material-id)
                           location (assoc :location-id (resolve-id env location))))]
    (event! env {:type propagation.activity/created
                 :by by
                 :at at
                 :resource-type :propagation
                 :resource-id (:propagation/id propagation)
                 :data {:propagation-type (:propagation/type propagation)
                        :parent-accession-id (:propagation/parent-accession-id propagation)}})
    (stamp! env :propagation (:propagation/id propagation) at)
    (when-let [fields (:material produces)]
      (add-material! env
                     {:accession-id (:propagation/parent-accession-id propagation)
                      :propagation-id (:propagation/id propagation)}
                     fields))
    (when-let [fields (:accession produces)]
      (add-accession! env propagation fields))))

(defn- link-text
  "What the upload route records as the link's text. `link-info` also builds
  the record's URL, which reads the router a request would have bound, so one
  is bound here."
  [db media-link separator]
  (binding [z/*router* (reitit/router (server/routes))]
    (:text (link-info/link-info db media-link separator))))

(defn- add-media!
  "As an upload from a record's Media tab does it: one media row, its link,
  and one event naming what it was linked to. The object is copied from the
  staged baseline to the demo's own prefix."
  [{:keys [db photos sizes bucket copy-fn separator] :as env}
   {:keys [file title link by at]}]
  (let [photo (or (get photos file)
                  (throw (ex-info (format "photos.edn has no %s" file) {:file file})))
        size (or (get sizes file)
                 (throw (ex-info (format "%s was not staged" file) {:file file})))
        s3-key (str media-key-prefix file)
        _ (copy-fn bucket (str photos/staging-prefix file) s3-key)
        media (media.i/create! db {:s3-bucket bucket
                                   :s3-key s3-key
                                   :title title
                                   :size-in-bytes size
                                   :media-type (:media-type photo)
                                   :created-by (user-id env by)})
        media-link (media.i/link! db (:media/id media) (resolve-id env link) (resource-type link))]
    (when (error.i/error? media-link)
      (throw (ex-info (format "Could not link %s to %s" file (pr-str link))
                      {:file file :link link :error media-link})))
    (event! env {:type media.activity/created
                 :by by
                 :at at
                 :resource-type :media
                 :resource-id (:media/id media)
                 :data {:s3-key s3-key
                        :media-type (:media/media-type media)
                        :link-resource-type (:media-link/resource-type media-link)
                        :link-resource-id (:media-link/resource-id media-link)
                        :link-text (link-text db media-link separator)}})
    (stamp! env :media (:media/id media) at)))

(defn enrich!
  "Add `data-dir/enrich.edn` to the garden in `db`.

  `loaded` is the import's `{[table source-id] sepal-id}`. `sizes` is
  `demo.photos/staged-sizes`'s result. `copy-fn` takes a bucket and two keys and
  defaults to an S3 copy through the settings a garden reads."
  [db {:keys [loaded data-dir shift-days media-bucket sizes copy-fn]
       :or {media-bucket photos/default-bucket}}]
  (let [{:keys [media parentage propagations archive-locations]}
        (edn/read-string (slurp (fs/file data-dir "enrich.edn")))
        client (delay (photos/s3-client))
        env {:db db
             :loaded loaded
             :days shift-days
             :photos (into {} (map (juxt :file identity)) (photos/read-photos data-dir))
             :sizes sizes
             :bucket media-bucket
             :copy-fn (or copy-fn #(photos/s3-copy @client %1 %2 %3))
             :separator (settings.i/get-value db "codes.material_separator")}]
    (run! #(archive-location! env %) archive-locations)
    (run! #(set-parentage! env %) parentage)
    (run! #(add-propagation! env %) propagations)
    (run! #(add-media! env %) media)
    nil))
