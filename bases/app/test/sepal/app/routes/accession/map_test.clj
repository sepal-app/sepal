(ns sepal.app.routes.accession.map-test
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [integrant.core :as ig]
            [peridot.core :as peri]
            [sepal.accession.interface :as accession.i]
            [sepal.app.json :as json]
            [sepal.app.routes.accession.map :as accession.map]
            [sepal.app.test :as app.test]
            [sepal.app.test.fixtures :as tf]
            [sepal.app.test.system :refer [*db* default-system-fixture]]
            [sepal.collection.interface :as coll.i]
            [sepal.taxon.interface :as taxon.i]
            [sepal.user.interface :as user.i]))

(use-fixtures :once default-system-fixture)

(defn- fixtures []
  {[::user.i/factory :key/user] {:db *db* :password "testpassword123" :role :reader}
   [::taxon.i/factory :key/taxon] {:db *db*}
   [::accession.i/factory :key/located] {:db *db* :taxon (ig/ref :key/taxon) :data {:provenance-type :wild}}
   [::accession.i/factory :key/unlocated] {:db *db* :taxon (ig/ref :key/taxon)}
   [::accession.i/factory :key/ed50] {:db *db* :taxon (ig/ref :key/taxon)}
   [::coll.i/factory :key/located-collection] {:db *db* :accession (ig/ref :key/located)
                                               :country "Belize" :geo-uncertainty 250
                                               :geo-coordinates {:lat 17.25 :lng -88.77 :srid 4326}}
   [::coll.i/factory :key/unlocated-collection] {:db *db* :accession (ig/ref :key/unlocated)
                                                 :country "Belize"}
   [::coll.i/factory :key/ed50-collection] {:db *db* :accession (ig/ref :key/ed50)
                                            :country "France"
                                            :geo-coordinates {:lat 48.85 :lng 2.35 :srid 4230}}})

(defn- features [user q]
  (let [sess (app.test/login (:user/email user) "testpassword123")
        {:keys [response]} (peri/request sess "/accession/map/" :params {:q q})]
    (is (= 200 (:status response)))
    (into {}
          (map (juxt #(get-in % [:properties :id]) identity))
          (:features (json/parse-str (:body response) :key-fn keyword)))))

(deftest test-points
  (tf/testing "one point per accession with coordinates"
    (fixtures)
    (fn [{:keys [user located unlocated]}]
      (let [found (features user "")
            point (get found (:accession/id located))]
        (is (= {:type "Point" :coordinates [-88.77 17.25]} (:geometry point)))
        (is (= {:id (:accession/id located)
                :code (:accession/code located)
                :category "wild"
                :uncertainty 250
                :country "Belize"
                :srid 4326
                :panel-url (str "/accession/" (:accession/id located) "/panel/")}
               (select-keys (:properties point) [:id :code :category :uncertainty :country :srid :panel-url]))))
      (is (not (contains? (features user "") (:accession/id unlocated)))
          "a collection with no coordinates is not a point"))))

(deftest test-other-datums-convert
  (tf/testing "an ED50 point arrives in WGS-84, with its stored SRID"
    (fixtures)
    (fn [{:keys [user ed50]}]
      (let [{:keys [geometry properties]} (get (features user "") (:accession/id ed50))
            [lng lat] (:coordinates geometry)]
        (is (< (abs (- 2.3487263930733024 lng)) 1e-9))
        (is (< (abs (- 48.84908835178697 lat)) 1e-9))
        (is (= 4230 (:srid properties)))))))

(deftest test-search-narrows-the-points
  (tf/testing "a filtered search keeps the coordinates predicate"
    (fixtures)
    (fn [{:keys [user located unlocated ed50]}]
      (let [found (features user "country:Belize")]
        (is (contains? found (:accession/id located)))
        (is (not (contains? found (:accession/id unlocated))))
        (is (not (contains? found (:accession/id ed50))))))))

(deftest test-turned-off
  (tf/testing "the endpoint answers 404 when the map is off"
    (fixtures)
    (fn [{:keys [user]}]
      (app.test/with-features-off *db* [:map]
        #(let [sess (app.test/login (:user/email user) "testpassword123")]
           (is (= 404 (:status (:response (peri/request sess "/accession/map/"))))))))))

(deftest test-category
  (is (= "wild" (accession.map/category "wild")))
  (doseq [p ["cultivated" "not_wild" "purchase"]]
    (is (= "not-wild" (accession.map/category p)) p))
  (is (= "unknown" (accession.map/category "insufficient_data")))
  (is (= "unknown" (accession.map/category nil))))
