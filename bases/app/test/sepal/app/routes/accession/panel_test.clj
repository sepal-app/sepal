(ns sepal.app.routes.accession.panel-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [integrant.core :as ig]
            [peridot.core :as peri]
            [sepal.accession.interface :as accession.i]
            [sepal.app.test :as app.test]
            [sepal.app.test.fixtures :as tf]
            [sepal.app.test.system :refer [*db* default-system-fixture]]
            [sepal.collection.interface :as coll.i]
            [sepal.taxon.interface :as taxon.i]
            [sepal.user.interface :as user.i])
  (:import [org.jsoup Jsoup]))

(use-fixtures :once default-system-fixture)

(defn- summary-value
  "The value rendered beside a Summary label, or nil when the row is absent.
  `summary-section` emits each pair as a dt/dd in one dl, so the value is the
  labelled dt's next sibling."
  [body label]
  (some (fn [dt]
          (when (= label (.text dt))
            (some-> (.nextElementSibling dt) (.text))))
        (.select body "dl.spl-kv dt.spl-k")))

(defn- collection-section
  "The panel's Collection section, which the detail page's Collection tab
  shares a name with."
  [body]
  (some (fn [section]
          (when (= "Collection" (.ownText (.selectFirst section ".spl-collapse-title span")))
            section))
        (.select body ".spl-collapse")))

(deftest test-the-panel-shows-the-receipt-fields
  (tf/testing "GET /accession/:id/ renders both receipt rows"
    {[::user.i/factory :key/user] {:db *db*
                                   :password "testpassword123"
                                   :role :reader}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/accession]
     {:db *db*
      :taxon (ig/ref :key/taxon)
      ;; quantity 0 on purpose: an accession recorded with nothing received is
      ;; a real state, and `summary-section` drops a nil value -- so this also
      ;; proves 0 is not being treated as absent.
      :data {:received-type :bare_root_plant :quantity-received 0}}}
    (fn [{:keys [user accession]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess (str "/accession/" (:accession/id accession) "/"))
            body (Jsoup/parse ^String (:body response))]
        (is (= 200 (:status response)))
        (is (= "Bare root plant" (summary-value body "Received as"))
            "underscores render as spaces -- `format-provenance-type` would give Bare_root_plant")
        (is (= "0" (summary-value body "Quantity received"))
            "zero renders; it is truthy in Clojure, so summary-section keeps it")))))

(deftest test-the-panel-omits-the-receipt-rows-when-unset
  (tf/testing "GET /accession/:id/ for an accession with neither field"
    {[::user.i/factory :key/user] {:db *db*
                                   :password "testpassword123"
                                   :role :reader}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/accession]
     {:db *db*
      :taxon (ig/ref :key/taxon)
      :data {:received-type nil :quantity-received nil}}}
    (fn [{:keys [user accession]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess (str "/accession/" (:accession/id accession) "/"))
            body (Jsoup/parse ^String (:body response))]
        (is (= 200 (:status response)))
        (is (nil? (summary-value body "Received as")))
        (is (nil? (summary-value body "Quantity received")))))))

(deftest test-the-panel-shows-the-receipt-dates
  (tf/testing "the panel carried what arrived and how much of it, but not when
               — so the dates were only visible by opening the form"
    {[::user.i/factory :key/user] {:db *db*
                                   :password "testpassword123"
                                   :role :reader}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/accession]
     {:db *db*
      :taxon (ig/ref :key/taxon)
      :data {:date-received "2026-03-04" :date-accessioned "2026-03-05"}}}
    (fn [{:keys [user accession]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess (str "/accession/" (:accession/id accession) "/"))
            body (Jsoup/parse ^String (:body response))]
        (is (= 200 (:status response)))
        (is (= "Mar 4, 2026" (summary-value body "Date received")))
        (is (= "Mar 5, 2026" (summary-value body "Date accessioned")))))))

(deftest test-the-panel-omits-the-receipt-dates-when-unset
  (tf/testing "an accession with no dates shows no empty rows"
    {[::user.i/factory :key/user] {:db *db*
                                   :password "testpassword123"
                                   :role :reader}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/accession]
     {:db *db*
      :taxon (ig/ref :key/taxon)
      :data {:date-received nil :date-accessioned nil}}}
    (fn [{:keys [user accession]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess (str "/accession/" (:accession/id accession) "/"))
            body (Jsoup/parse ^String (:body response))]
        (is (nil? (summary-value body "Date received")))
        (is (nil? (summary-value body "Date accessioned")))))))

(deftest test-the-panel-shows-the-collection
  (tf/testing "the collection's fields, with the datum named when it is not WGS 84"
    {[::user.i/factory :key/user] {:db *db*
                                   :password "testpassword123"
                                   :role :reader}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/accession] {:db *db* :taxon (ig/ref :key/taxon)}
     [::coll.i/factory :key/collection]
     {:db *db*
      :accession (ig/ref :key/accession)
      :collector "M. Meadows"
      :collectors-code "MM-12"
      :collected-date "2009-07-15"
      :country "Belize"
      :province "Toledo"
      :locality "Columbia River Forest Reserve"
      :habitat "Limestone karst"
      :geo-coordinates {:lat 16.3333 :lng -89.1333 :srid 4269}
      :geo-uncertainty 1500
      :elevation 420
      :elevation-accuracy 10}}
    (fn [{:keys [user accession]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess (str "/accession/" (:accession/id accession) "/"))
            body (Jsoup/parse ^String (:body response))]
        (is (= 200 (:status response)))
        (is (= "M. Meadows" (summary-value body "Collector")))
        (is (= "MM-12" (summary-value body "Collector's Number")))
        (is (= "Jul 15, 2009" (summary-value body "Collection Date")))
        (is (= "Belize" (summary-value body "Country")))
        (is (= "Toledo" (summary-value body "Province/State")))
        (is (= "Columbia River Forest Reserve" (summary-value body "Locality")))
        (is (= "Limestone karst" (summary-value body "Habitat")))
        (is (= "16.3333, -89.1333 (NAD 83) ± 1,500 m" (summary-value body "Coordinates")))
        (is (= "420 m ± 10 m" (summary-value body "Elevation")))))))

(deftest test-the-panel-shows-wgs-84-coordinates-without-a-datum
  (tf/testing "WGS 84 is the default, so it goes unnamed"
    {[::user.i/factory :key/user] {:db *db*
                                   :password "testpassword123"
                                   :role :reader}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/accession] {:db *db* :taxon (ig/ref :key/taxon)}
     [::coll.i/factory :key/collection]
     {:db *db*
      :accession (ig/ref :key/accession)
      :geo-coordinates {:lat 17.25 :lng -88.77 :srid 4326}
      :geo-uncertainty nil
      :elevation nil}}
    (fn [{:keys [user accession]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess (str "/accession/" (:accession/id accession) "/"))
            body (Jsoup/parse ^String (:body response))]
        (is (= "17.25, -88.77" (summary-value body "Coordinates")))
        (is (nil? (summary-value body "Elevation")))))))

(deftest test-the-panel-collection-is-empty-without-one
  (tf/testing "an accession with no collection record shows the section as none"
    {[::user.i/factory :key/user] {:db *db*
                                   :password "testpassword123"
                                   :role :reader}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/accession] {:db *db* :taxon (ig/ref :key/taxon)}}
    (fn [{:keys [user accession]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess (str "/accession/" (:accession/id accession) "/"))
            section (collection-section (Jsoup/parse ^String (:body response)))]
        (is (some? section))
        (is (some? (.selectFirst section "input[disabled]")))
        (is (nil? (.selectFirst section "dl.spl-kv dt")))))))
