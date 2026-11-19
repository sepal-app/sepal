(ns sepal.mail.interface-test
  (:require [clojure.test :refer [deftest is testing]]
            [integrant.core :as ig]
            [sepal.mail.core :as core]
            [sepal.mail.interface :as mail.i]
            [sepal.mail.interface.protocols :as mail.p]
            [taoensso.telemere :as tel]))

(deftest test-create-session
  (testing "creates session with starttls"
    (let [session (core/create-session {:host "smtp.example.com"
                                        :port 587
                                        :username "user"
                                        :password "pass"
                                        :auth true
                                        :tls "starttls"})]
      (is (some? session))
      (is (= "smtp.example.com" (.getProperty session "mail.smtp.host")))
      (is (= "587" (.getProperty session "mail.smtp.port")))
      (is (= "true" (.getProperty session "mail.smtp.auth")))
      (is (= "true" (.getProperty session "mail.smtp.starttls.enable")))))

  (testing "creates session with ssl"
    (let [session (core/create-session {:host "smtp.example.com"
                                        :port 465
                                        :username "user"
                                        :password "pass"
                                        :auth true
                                        :tls "ssl"})]
      (is (some? session))
      (is (= "true" (.getProperty session "mail.smtp.ssl.enable")))))

  (testing "creates session with no tls"
    (let [session (core/create-session {:host "smtp.example.com"
                                        :port 25
                                        :auth false
                                        :tls "none"})]
      (is (some? session))
      (is (nil? (.getProperty session "mail.smtp.starttls.enable")))
      (is (nil? (.getProperty session "mail.smtp.ssl.enable"))))))

(deftest test-integrant-init
  (testing "creates client via integrant"
    (let [client (ig/init-key ::mail.i/client {:host "smtp.example.com"
                                               :port 587
                                               :username "user"
                                               :password "pass"
                                               :auth true
                                               :tls "starttls"})]
      (is (some? client))
      (is (satisfies? mail.p/MailClient client)))))

(deftest test-debug-is-off-unless-asked-for
  (testing "a session logs nothing by default"
    ;; It prints every address and every server reply, so it is not something to
    ;; leave on.
    (is (false? (.getDebug (core/create-session {:host "smtp.example.org" :port 587})))))

  (testing "and can be turned on, by boolean or by the string an env var gives"
    ;; Without it a refused message and an accepted one are indistinguishable to
    ;; the caller: send-message returns {:status :sent} either way.
    (is (true? (.getDebug (core/create-session {:host "h" :debug true}))))
    (is (true? (.getDebug (core/create-session {:host "h" :debug "true"}))))))

(deftest test-discarding-client
  (let [client (mail.i/discarding-client "demo")
        message {:from "a@example.org" :to "b@example.org" :subject "s" :body "secret-link"}]
    (is (satisfies? mail.p/MailClient client))
    (is (= {:status :discarded} (mail.i/send-message client message)))

    (testing "it logs who and what, never the body"
      (let [signal (tel/with-signal (mail.i/send-message client message))]
        (is (= :info (:level signal)))
        (is (= "Discarded outbound mail" (:msg_ signal)))
        (is (= {:label "demo" :to "b@example.org" :subject "s"} (:data signal)))
        (is (not (re-find #"secret-link" (pr-str signal))))))))
