(ns sepal.app.routes.settings.security
  (:require [failjure.core :as f]
            [sepal.app.authorization :as authz]
            [sepal.app.flash :as flash]
            [sepal.app.http-response :as http]
            [sepal.app.routes.settings.layout :as layout]
            [sepal.app.routes.settings.routes :as settings.routes]
            [sepal.app.ui.form :as form]
            [sepal.i18n.interface :refer [N_ tr]]
            [sepal.user.interface :as user.i]
            [sepal.user.interface.activity :as user.activity]
            [sepal.validation.interface :as validation.i]
            [zodiac.core :as z]))

(defn password-form [& {:keys [errors]}]
  (form/form
    {:method "post"
     :action (z/url-for settings.routes/security)}
    (form/anti-forgery-field)
    (form/input-field :label (tr "Current password")
                      :name "current_password"
                      :type "password"
                      :required true
                      :errors (:current_password errors))
    (form/input-field :label (tr "New password")
                      :name "new_password"
                      :type "password"
                      :required true
                      :errors (:new_password errors))
    (form/input-field :label (tr "Confirm new password")
                      :name "confirm_password"
                      :type "password"
                      :required true
                      :errors (:confirm_password errors))
    [:div {:class "mt-4"}
     (layout/save-button (tr "Change password"))]))

(defn render
  "The security page. A viewer who may not change their password -- a shared
  user -- gets a notice in place of the form."
  [& {:keys [viewer errors flash]}]
  (layout/layout
    :viewer viewer
    :current-route settings.routes/security
    :category (tr "Account")
    :title (tr "Security")
    :flash flash
    :content (if (authz/user-has-permission? viewer authz/security-edit)
               (password-form :errors errors)
               [:div {:class "spl-alert spl-alert--info"}
                [:p (tr "This account is shared, so its details can't be changed.")]])))

(def FormParams
  [:and
   [:map {:closed true}
    form/AntiForgeryField
    [:current_password [:string {:min 1}]]
    [:new_password [:string {:min 8}]]
    [:confirm_password [:string {:min 1}]]]
   [:fn {:error/message (N_ "New passwords don't match")
         :error/path [:confirm_password]}
    (fn [{:keys [new_password confirm_password]}]
      (= new_password confirm_password))]])

(defn handler [{:keys [::z/context flash form-params request-method viewer]}]
  (let [{:keys [db]} context]
    (case request-method
      :post
      (f/attempt-all [data (validation.i/validate-form-values FormParams form-params)]
        (let [{:keys [current_password new_password]} data]
          (if (user.i/verify-password db (:user/email viewer) current_password)
            (do
              (user.i/set-password! db (:user/id viewer) new_password)
              (user.activity/create! db
                                     (:user/id viewer)  ;; created-by
                                     viewer             ;; user entity
                                     {})                ;; additional data
              (-> (http/see-other settings.routes/security)
                  (flash/success (tr "Password changed successfully"))))
            (-> (http/see-other settings.routes/security)
                (flash/error (tr "Current password is incorrect")))))
        (f/when-failed [e]
          (http/failure-flash e (http/see-other settings.routes/security) (tr "Could not change the password"))))

      (render :viewer viewer :flash flash))))
