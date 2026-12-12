(ns sepal.user.core
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [integrant.core :as ig]
            [malli.core :as m]
            [malli.experimental.time.generator]
            [malli.generator :as mg]
            [malli.transform :as mt]
            [next.jdbc.sql :as jdbc.sql]
            [sepal.database.interface :as db.i]
            [sepal.store.interface :as store.i]
            [sepal.user.interface.spec :as spec])
  (:import [com.password4j Password]))

(defn get-by-id
  [db id]
  {:pre [(pos-int? id)]}
  (store.i/get-by-id db :user id spec/User))

(defn get-by-email
  [db email]
  (when email
    (some->> {:select :*
              :from :user
              :where [:= [:lower :email] (str/lower-case email)]}
             (db.i/execute-one! db)
             (store.i/coerce spec/User))))

(defn- build-where-clause [{:keys [q status exclude-status]}]
  (let [conditions (cond-> [:and]
                     q (conj [:or
                              [:like :email (str "%" q "%")]
                              [:like :full_name (str "%" q "%")]])
                     status (conj [:= :status (name status)])
                     exclude-status (conj [:!= :status (name exclude-status)]))]
    (when (not= conditions [:and])
      conditions)))

(defn get-all
  "Returns all users, optionally filtered.
   Options:
   - :q              - Search by name or email
   - :status         - Filter by status (:active, :archived, :invited)
   - :exclude-status - Exclude users with this status"
  [db & {:keys [q status exclude-status]}]
  (let [columns (:store/columns (m/properties spec/User))]
    (->> (cond-> {:select columns
                  :from :user
                  :order-by [:full_name :email]}
           (or q status exclude-status)
           (assoc :where (build-where-clause {:q q :status status :exclude-status exclude-status})))
         (db.i/execute! db)
         (map #(store.i/coerce spec/User %)))))

(defn count-by-role
  "Returns the count of users with the given role."
  [db role]
  (db.i/count db {:select [1]
                  :from :user
                  :where [:= :role (name role)]}))

(defn count-all
  "Returns the count of every user in the garden, whatever their role or status."
  [db]
  (db.i/count db {:select [1]
                  :from :user}))

(defn get-by-role
  "Returns all users with the given role."
  [db role]
  (let [columns (:store/columns (m/properties spec/User))]
    (->> {:select columns
          :from :user
          :where [:and
                  [:= :role (name role)]
                  [:= :status "active"]]
          :order-by [:full_name :email]}
         (db.i/execute! db)
         (map #(store.i/coerce spec/User %)))))

;; NOTE: scrypt is intentionally slow (~100ms per hash) to prevent brute-force attacks.
;; This adds up in tests when many users are created. Future optimization options:
;; - Use a faster hash (e.g., bcrypt with low rounds) in test mode
;; - Pre-compute and reuse hashed passwords in test factories
;; - Create users without passwords when not testing auth flows
(defn- encrypt-password [password]
  (-> (Password/hash password)
      (.addRandomSalt)
      (.withScrypt)
      (.getResult)))

(defn create!
  "Create a user.

  The password key should be the unencrypted password.
  "
  [db {:keys [password] :as data}]
  (let [data (when password (update data :password encrypt-password))]
    (store.i/create! db :user data spec/CreateUser spec/User)))

(defn exists? [db email]
  (when email
    (db.i/exists? db {:select 1
                      :from :user
                      :where [:= [:lower :email] (str/lower-case email)]})))

(defn set-password! [db id password]
  (store.i/update! db
                   :user
                   id
                   {:password (encrypt-password password)}
                   spec/SetPassword
                   spec/User))

(defn verify-password [db email password]
  (when (and email password)
    (when-let [user (->> {:select [:id :email :password :full_name :role :status :shared]
                          :from :user
                          :where [:and
                                  [:= [:lower :email] (str/lower-case email)]
                                  [:= :status "active"]]}
                         (db.i/execute-one! db))]
      (when (-> (Password/check password (:user/password user))
                (.withScrypt))
        (store.i/coerce spec/User (dissoc user :user/password))))))

(defn update!
  "Update user (full_name, email)."
  [db id data]
  (store.i/update! db :user id data spec/UpdateUser spec/User))

(defn delete-all!
  "Delete all users. For testing only."
  [db]
  (db.i/execute-one! db {:delete-from :user}))

(create-ns 'sepal.user.interface)
(alias 'user.i 'sepal.user.interface)

(defn factory [{:keys [db status shared] :as args}]
  (let [data (-> (mg/generate spec/CreateUser)
                 (merge (m/decode spec/CreateUser args (mt/strip-extra-keys-transformer)))
                 ;; Remove :id so SQLite auto-generates it, avoiding conflicts
                 ;; with IDs from tests that use create! directly
                 (dissoc :id)
                 ;; Ensure status is explicitly set for tests (default to :active)
                 (cond-> (not status) (assoc :status :active))
                 ;; Not shared unless asked: a shared user cannot save its
                 ;; profile or password, which no other test expects
                 (cond-> (nil? shared) (assoc :shared false)))
        result (create! db data)]
    (vary-meta result assoc :db db)))

(defmethod ig/halt-key! ::user.i/factory [_ data]
  (when data
    (let [{:keys [db]} (meta data)]
      (jdbc.sql/delete! db :user {:id (:user/id data)}))))

(defn set-list-columns!
  "Save one list's column choices, or remove them when `overrides` is nil.
  Updates that list's entry in place, so a save from one tab doesn't undo a
  change to another list made in a second."
  [db id list-key overrides]
  (let [path (str "$." (name list-key))]
    (db.i/execute-one! db
                       {:update :user
                        :set {:list_columns
                              (if overrides
                                [:json_set [:coalesce :list_columns "{}"]
                                 path
                                 [:json (json/write-str overrides)]]
                                [:json_remove :list_columns path])}
                        :where [:= :id id]})))
