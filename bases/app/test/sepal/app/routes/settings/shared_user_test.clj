(ns sepal.app.routes.settings.shared-user-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [peridot.core :as peri]
            [sepal.app.test :as app.test]
            [sepal.app.test.system :refer [*db* default-system-fixture]]
            [sepal.test.interface :as test.i]
            [sepal.user.interface :as user.i])
  (:import [org.jsoup Jsoup]))

(use-fixtures :once default-system-fixture)

(def ^:private password "shared-password")

(defn- shared-user!
  "A shared admin, the kind a demo garden signs everyone in as."
  []
  (user.i/create! *db* {:email (str "shared-" (random-uuid) "@test.com")
                        :password password :full-name "Shared"
                        :role :admin :status :active :shared true}))

(defn- create-user! [role]
  (let [email (str (name role) "-" (random-uuid) "@test.com")]
    (user.i/create! *db* {:email email :password password :role role :status :active})))

(defn- token [sess]
  (-> (peri/request sess "/settings/profile") :response test.i/response-anti-forgery-token))

(deftest test-shared-user-profile-is-read-only
  (let [user (shared-user!)
        sess (app.test/login (:user/email user) password)]
    (testing "the profile page shows the details read-only, with no save button"
      (let [body (Jsoup/parse ^String (:body (:response (peri/request sess "/settings/profile"))))]
        (is (= (:user/email user) (.attr (.selectFirst body "input[name=email]") "value")))
        (is (.hasAttr (.selectFirst body "input[name=email]") "readonly"))
        (is (.hasAttr (.selectFirst body "input[name=full-name]") "readonly"))
        (is (.hasAttr (.selectFirst body "select[name=language]") "disabled"))
        (is (nil? (.selectFirst body "form[action=/settings/profile] button[type=submit]")))
        (is (str/includes? (.text body) "This account is shared"))))

    (testing "a POST is refused and changes nothing"
      (let [sess (peri/request sess "/settings/profile"
                               :request-method :post
                               :params {:__anti-forgery-token (token sess)
                                        :full-name "Someone else"
                                        :email "elsewhere@test.com"
                                        :language "es"})]
        (is (= 403 (:status (:response sess))))
        (is (= (select-keys user [:user/email :user/full-name :user/language])
               (select-keys (user.i/get-by-id *db* (:user/id user))
                            [:user/email :user/full-name :user/language])))))))

(deftest test-shared-user-password-cannot-change
  (let [user (shared-user!)
        sess (app.test/login (:user/email user) password)]
    (testing "the security page has no password form"
      (let [body (Jsoup/parse ^String (:body (:response (peri/request sess "/settings/security"))))]
        (is (nil? (.selectFirst body "input[name=new_password]")))
        (is (str/includes? (.text body) "This account is shared"))))

    (testing "a POST is refused and leaves the password as it was"
      (let [sess (peri/request sess "/settings/security"
                               :request-method :post
                               :params {:__anti-forgery-token (token sess)
                                        :current_password password
                                        :new_password "taken-over-now"
                                        :confirm_password "taken-over-now"})]
        (is (= 403 (:status (:response sess))))
        (is (user.i/verify-password *db* (:user/email user) password))
        (is (not (user.i/verify-password *db* (:user/email user) "taken-over-now")))))))

(deftest test-shared-user-role-cannot-change
  (testing "a shared admin cannot demote itself, though another admin exists"
    (let [user (shared-user!)
          _other-admin (create-user! :admin)
          sess (app.test/login (:user/email user) password)
          {:keys [response]} (peri/request sess (str "/settings/users/" (:user/id user) "/role")
                                           :request-method :post
                                           :params {:__anti-forgery-token (token sess)
                                                    :role "reader"})]
      (is (= 422 (:status response)))
      (is (= :admin (:user/role (user.i/get-by-id *db* (:user/id user)))))))

  (testing "another admin is offered no role menu for a shared user, and is refused a change"
    (let [user (shared-user!)
          admin (create-user! :admin)
          sess (app.test/login (:user/email admin) password)
          users-page (Jsoup/parse ^String (:body (:response (peri/request sess "/settings/users"))))
          _ (is (str/includes? (.text users-page) (:user/email user)))
          _ (is (nil? (.selectFirst users-page (str "select[id^=role-select-" (:user/id user) "-]"))))
          {:keys [response]} (peri/request sess (str "/settings/users/" (:user/id user) "/role")
                                           :request-method :post
                                           :params {:__anti-forgery-token (token sess)
                                                    :role "editor"})]
      (is (= 422 (:status response)))
      (is (= :admin (:user/role (user.i/get-by-id *db* (:user/id user))))))))

(deftest test-other-accounts-are-unaffected
  (let [admin (create-user! :admin)
        editor (create-user! :editor)
        sess (app.test/login (:user/email admin) password)]
    (testing "another account still changes its own email and password"
      (let [new-email (str "renamed-" (random-uuid) "@test.com")
            sess (peri/request sess "/settings/profile"
                               :request-method :post
                               :params {:__anti-forgery-token (token sess)
                                        :full-name ""
                                        :email new-email})]
        (is (= 303 (:status (:response sess))))
        (is (= new-email (:user/email (user.i/get-by-id *db* (:user/id admin)))))
        (let [sess (peri/request sess "/settings/security"
                                 :request-method :post
                                 :params {:__anti-forgery-token (token sess)
                                          :current_password password
                                          :new_password "a-new-password"
                                          :confirm_password "a-new-password"})]
          (is (= 303 (:status (:response sess))))
          (is (user.i/verify-password *db* new-email "a-new-password")))))

    (testing "an admin still changes another account's role"
      (let [{:keys [response]} (peri/request sess (str "/settings/users/" (:user/id editor) "/role")
                                             :request-method :post
                                             :params {:__anti-forgery-token (token sess)
                                                      :role "reader"})]
        (is (= 200 (:status response)))
        (is (= :reader (:user/role (user.i/get-by-id *db* (:user/id editor)))))))))
