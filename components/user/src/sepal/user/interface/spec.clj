(ns sepal.user.interface.spec
  (:require [clojure.data.json :as json]
            [clojure.string :as str]
            [sepal.i18n.interface :refer [N_]]
            [sepal.validation.interface :refer [email-re]]))

(def id pos-int?)

(defn normalize-email
  "Normalize email to lowercase for consistent storage and comparison."
  [email]
  (some-> email str/lower-case))

(def email
  [:re {:error/message (N_ "invalid email")
        :encode/store normalize-email
        :decode/form normalize-email}
   email-re])

(def password [:string {:min 8}])

(defn- name-encoder [v]
  (when v (name v)))

(def role [:enum {:decode/store keyword
                  :encode/store name-encoder}
           :admin :editor :reader])

(def status [:enum {:decode/store keyword
                    :encode/store name-encoder}
             :invited :active :archived])

(def shared
  "Whether many people sign in to this one account. A shared user cannot change
  its own email, password or language, and nobody can change its role."
  ;; The store decodes a write's values before encoding them, so the decoder
  ;; sees true as well as the stored 1.
  [:boolean
   {:decode/store #(if (boolean? %) % (= % 1))
    :encode/store #(if (true? %) 1 0)}])

(def role-labels
  "Display names for role, translated where they are rendered."
  {:admin (N_ "Admin")
   :editor (N_ "Editor")
   :reader (N_ "Reader")})

(def status-labels
  "Display names for status, translated where they are rendered."
  {:invited (N_ "Invited")
   :active (N_ "Active")
   :archived (N_ "Archived")})

(defn- decode-list-columns
  "The stored JSON, with keyword keys for the list and column names."
  [v]
  (if (string? v)
    (json/read-str v :key-fn keyword)
    v))

(def list-columns
  [:maybe [:map-of :keyword [:map-of :keyword :boolean]]])

(def User
  ;; Be explicit about which columns to select to avoid selecting the password by default
  [:map {:store/columns [:id :email :full-name :role :status :language :list-columns :shared]}
   [:user/id id]
   [:user/email email]
   [:user/full-name {:optional true} [:maybe :string]]
   [:user/role role]
   [:user/status status]
   [:user/shared shared]
   ;; A catalog locale such as "es". nil follows the browser.
   [:user/language {:optional true} [:maybe :string]]
   [:user/list-columns {:optional true :decode/store decode-list-columns} list-columns]])

(def CreateUser
  [:map
   [:id {:optional true} id]
   [:email email]
   [:password password]
   [:role role]
   [:full-name {:optional true} [:maybe :string]]
   [:status {:optional true} status]
   [:shared {:optional true} shared]])

(def SetPassword
  [:map
   [:password password]])

(def UpdateUser
  [:map
   [:full-name {:optional true} [:maybe :string]]
   [:email {:optional true} email]
   [:role {:optional true} role]
   [:status {:optional true} status]
   [:language {:optional true} [:maybe :string]]])
