(ns sepal.app.routes.settings.users.index
  (:require [ring.middleware.anti-forgery :refer [*anti-forgery-token*]]
            [sepal.app.authorization :as authz]
            [sepal.app.html :as html]
            [sepal.app.params :as params]
            [sepal.app.routes.settings.layout :as settings.layout]
            [sepal.app.routes.settings.routes :as settings.routes]
            [sepal.app.ui.icons.lucide :as lucide]
            [sepal.app.ui.table :as table]
            [sepal.i18n.interface :refer [tr]]
            [sepal.user.interface :as user.i]
            [sepal.user.interface.spec :as user.spec]
            [zodiac.core :as z]))

(def Params
  [:map
   [:q {:optional true} :string]
   [:show-archived {:optional true} :boolean]])

(defn- role-badge [role]
  (let [colors {:admin "spl-badge--info"
                :editor "spl-badge--neutral"
                :reader "spl-badge--neutral"}]
    [:span {:class (html/attr "spl-badge " (get colors role "spl-badge--neutral"))}
     (tr (user.spec/role-labels role))]))

(defn- status-badge [status]
  (let [colors {:active "spl-badge--ok"
                :archived "spl-badge--danger"
                :invited "spl-badge--danger"}]
    [:span {:class (html/attr "spl-badge " (get colors status "spl-badge--neutral"))}
     (tr (user.spec/status-labels status))]))

(defn- csrf-hx-vals []
  (str "{\"__anti-forgery-token\": \"" (force *anti-forgery-token*) "\"}"))

(defn- role-select
  "Dropdown to change user role."
  [user]
  (let [current-role (:user/role user)]
    [:select {:id (str "role-select-" (:user/id user) "-" (name current-role))
              :class "spl-input spl-select leading-none"
              :autocomplete "off"
              :hx-post (z/url-for settings.routes/users-update-role {:id (:user/id user)})
              :hx-swap "outerHTML"
              :hx-target "#users-table"
              :hx-vals (csrf-hx-vals)
              :name "role"}
     (for [role [:admin :editor :reader]]
       [:option {:value (name role)
                 :selected (= role current-role)}
        (tr (user.spec/role-labels role))])]))

(defn- action-buttons
  "Action buttons for a user row."
  [user viewer]
  (when (and (authz/user-has-permission? viewer authz/users-edit)
             (not= (:user/id user) (:user/id viewer)))
    [:div {:class "flex gap-1"}
     ;; Resend invitation button for invited users
     (when (= :invited (:user/status user))
       [:button {:class "spl-btn spl-btn--ghost spl-btn--sm"
                 :title (tr "Resend invitation")
                 :hx-post (z/url-for settings.routes/users-resend-invitation {:id (:user/id user)})
                 :hx-swap "none"
                 :hx-vals (csrf-hx-vals)
                 :hx-confirm "Resend invitation to this user?"}
        (lucide/mail :class "w-4 h-4")])
     ;; Archive/Activate buttons
     (if (= :archived (:user/status user))
       [:button {:class "spl-btn spl-btn--ghost spl-btn--sm"
                 :title (tr "Activate user")
                 :hx-post (z/url-for settings.routes/users-activate {:id (:user/id user)})
                 :hx-swap "outerHTML"
                 :hx-target "#users-table"
                 :hx-vals (csrf-hx-vals)}
        (lucide/user-check :class "w-4 h-4")]
       [:button {:class "spl-btn spl-btn--ghost spl-btn--sm"
                 :title (tr "Archive user")
                 :hx-post (z/url-for settings.routes/users-archive {:id (:user/id user)})
                 :hx-swap "outerHTML"
                 :hx-target "#users-table"
                 :hx-vals (csrf-hx-vals)
                 :hx-confirm "Are you sure you want to archive this user?"}
        (lucide/user-x :class "w-4 h-4")])]))

(defn- row-attrs [user]
  {:id (str "user-row-" (:user/id user))})

(defn- stacked-summary
  "What the name cell shows below 640px, where the table collapses to a single
  column. Without it a phone lists names with no way to tell an admin from a
  reader, or an active account from an archived one."
  [user]
  (table/summary (:user/email user)
                 (tr (user.spec/role-labels (:user/role user)))
                 (tr (user.spec/status-labels (:user/status user)))))

(defn- table-columns [viewer]
  [{:name (tr "Name")
    :type :text
    :priority 1
    :stacked stacked-summary
    :cell (fn [user] (or (:user/full-name user) "—"))}
   {:name (tr "Email")
    :type :text
    :priority 2
    :cell (fn [user] (:user/email user))}
   {:name (tr "Role")
    :type :text
    :priority 2
    :cell (fn [user]
            (if (and (authz/user-has-permission? viewer authz/users-change-role)
                     (not= (:user/id user) (:user/id viewer))
                     (not (:user/shared user)))
              (role-select user)
              (role-badge (:user/role user))))}
   {:name (tr "Status")
    :type :text
    :priority 2
    :cell (fn [user] (status-badge (:user/status user)))}
   {:name ""
    :type :text
    :priority 3
    :cell (fn [user] (action-buttons user viewer))}])

(defn- users-table [users viewer]
  (table/table :columns (table-columns viewer)
               :rows users
               :row-attrs row-attrs))

(defn users-table-container
  "Renders the users table container. Exported for use by action handlers."
  [db viewer & {:keys [show-archived q]}]
  (let [users (user.i/get-all db
                              :q q
                              :exclude-status (when-not show-archived :archived))]
    [:div {:id "users-table"}
     (users-table users viewer)]))

(defn- filter-controls
  "The same toolbar the resource lists use: search on the left, the action on
  the right, and the whole bar wrapping rather than overflowing on a phone."
  [params]
  [:div {:class "spl-toolbar"}
   [:div {:class "spl-search"}
    [:input {:name "q"
             :id "q"
             :type "search"
             :value (:q params)
             :placeholder (tr "Search...")
             :aria-label (tr "Search users")
             :class "spl-input spl-input--search"
             :hx-get (z/url-for settings.routes/users)
             :hx-trigger "keyup changed delay:300ms"
             :hx-select "#users-table"
             :hx-target "#users-table"
             :hx-swap "outerHTML"
             :hx-include "[name='show-archived']"}]]
   [:label {:class "flex items-center gap-2 text-sm cursor-pointer"}
    [:input {:type "checkbox"
             :name "show-archived"
             :value "true"
             :checked (:show-archived params)
             :class "spl-checkbox"
             :hx-get (z/url-for settings.routes/users)
             :hx-trigger "change"
             :hx-select "#users-table"
             :hx-target "#users-table"
             :hx-swap "outerHTML"
             :hx-include "[name='q']"}]
    [:span (tr "Show archived")]]
   [:a {:href (z/url-for settings.routes/users-invite)
        :class "spl-btn spl-btn--primary ml-auto"}
    (lucide/user-plus :class "w-4 h-4 mr-2")
    (tr "Invite User")]])

(defn render [& {:keys [db viewer params]}]
  (settings.layout/layout
    :viewer viewer
    :current-route settings.routes/users
    :category (tr "Organization")
    :title (tr "Users")
    :content-class "flex-1"
    :content
    [:div {:class "spl-table-card"}
     (filter-controls params)
     (users-table-container db viewer :show-archived (:show-archived params))]))

(defn handler [& {:keys [::z/context query-params viewer]}]
  (let [{:keys [db]} context
        params (params/decode Params query-params)]
    (render :db db
            :viewer viewer
            :params params)))
