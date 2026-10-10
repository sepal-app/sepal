(ns sepal.app.routes.accession.index-test
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [integrant.core :as ig]
            [next.jdbc.sql :as jdbc.sql]
            [peridot.core :as peri]
            [sepal.accession.interface :as accession.i]
            [sepal.app.test :as app.test]
            [sepal.app.test.fixtures :as tf]
            [sepal.app.test.system :refer [*db* default-system-fixture]]
            [sepal.collection.interface :as coll.i]
            [sepal.contact.interface :as contact.i]
            [sepal.settings.interface :as settings.i]
            [sepal.taxon.interface :as taxon.i]
            [sepal.user.interface :as user.i])
  (:import [org.jsoup Jsoup]))

(use-fixtures :once default-system-fixture)

(defn- fixtures
  "A function, not a def: *db* is bound by the fixture at run time, so reading
   it at namespace load captures nil."
  []
  {[::user.i/factory :key/user] {:db *db*
                                 :password "testpassword123"
                                 :role :editor}
   [::taxon.i/factory :key/taxon] {:db *db*}
   [::accession.i/factory :key/accession] {:db *db* :taxon (ig/ref :key/taxon)}})

(defn- list-page [user]
  (let [sess (app.test/login (:user/email user) "testpassword123")
        {:keys [response]} (-> sess (peri/request "/accession/"))]
    (Jsoup/parse ^String (:body response))))

(deftest test-list-renders-the-new-table
  (tf/testing "the list uses the spl- table rather than DaisyUI's"
    (fixtures)
    (fn [{:keys [user]}]
      (let [body (list-page user)]
        (is (some? (.selectFirst body "table.spl-table")))
        (is (some? (.selectFirst body ".spl-table-card"))
            "the list sits in the spl- card")
        (is (nil? (.selectFirst body ".spl-table-card.rounded-box"))
            "the DaisyUI card wrapper is gone from the table container")))))

(deftest test-columns-carry-type-and-priority
  (tf/testing "column metadata drives width, face and responsive shedding"
    (fixtures)
    (fn [{:keys [user]}]
      (let [body (list-page user)]
        (is (some? (.selectFirst body "th.spl-col--identifier")) "Code")
        (is (some? (.selectFirst body "th.spl-col--name")) "Taxon")
        (is (some? (.selectFirst body "th.spl-col--text")) "Provenance")
        (is (some? (.selectFirst body "th.spl-col--date")) "Received")
        (is (some? (.selectFirst body "th.spl-shed-3"))
            "the lowest-priority column sheds first")))))

(deftest test-taxon-cell-goes-through-the-name-renderer
  (tf/testing "principle 2: every scientific name renders through one function"
    (fixtures)
    (fn [{:keys [user]}]
      (let [body (list-page user)]
        (is (some? (.selectFirst body "td .spl-name"))
            "the taxon cell uses ui.taxon-name/render")
        (is (some? (.selectFirst body "td i.spl-sci"))
            "the italicised part is a real <i>, not a CSS class on the cell")))))

(deftest test-row-navigation-is-keyboard-reachable
  (tf/testing "the row's click handler is an enhancement; the anchor is the
               actual affordance and must be focusable"
    (fixtures)
    (fn [{:keys [user accession]}]
      (let [body (list-page user)
            href (str "/accession/" (:accession/id accession) "/")
            link (.selectFirst body (str "td a[href='" href "']"))]
        (is (some? link) "the code cell links to the accession")
        (is (not (.hasAttr link "tabindex"))
            "no tabindex override that would remove it from tab order")))))

(deftest test-panel-has-a-close-control
  (tf/testing "the panel appears on row click and must be dismissible"
    (fixtures)
    (fn [{:keys [user]}]
      (let [body (list-page user)
            close (.selectFirst body "[data-panel-close]")]
        (is (some? close) "there is a control that clears the selection")
        (is (seq (.attr close "aria-label"))
            "the close control has an accessible name")))))

(deftest test-identifier-cell-carries-stacked-content-for-phones
  (tf/testing "below 640px the table collapses to one column whose cell stacks
               the row; the stacked text renders in .spl-cell-narrow"
    (fixtures)
    (fn [{:keys [user]}]
      (let [body (list-page user)
            cell (.selectFirst body "td.spl-col--identifier")]
        (is (some? cell))
        (is (seq (.text (.selectFirst cell ".spl-cell-narrow")))
            "the identifier cell carries the phone-width summary")))))

(deftest test-created-searches-the-gardens-day
  (tf/testing "created:DAY matches what was created on that day in the garden"
    (fixtures)
    (fn [{:keys [user accession]}]
      ;; 7:00 PM on March 13 in Belize, which UTC already calls the 14th.
      (jdbc.sql/update! *db* :accession {:created_at "2026-03-14 01:00:00"}
                        {:id (:accession/id accession)})
      (settings.i/set-value! *db* "organization.timezone" "America/Belize")
      (try
        (let [sess (app.test/login (:user/email user) "testpassword123")
              listed? (fn [q]
                        (let [{:keys [response]} (peri/request sess "/accession/" :params {:q q})]
                          (some? (.selectFirst (Jsoup/parse ^String (:body response))
                                               (format "tr:contains(%s)" (:accession/code accession))))))]
          (is (listed? "created:2026-03-13") "the garden's day")
          (is (not (listed? "created:2026-03-14")) "not the UTC day")
          (is (listed? "created:<=2026-03-13") "on or before includes the day itself")
          (is (not (listed? "created:>2026-03-13")) "after excludes the day itself"))
        (finally
          (settings.i/set-value! *db* "organization.timezone" "UTC"))))))

(defn- get-page [sess params & {:keys [headers]}]
  (let [sess (reduce-kv peri/header sess (or headers {}))
        {:keys [response]} (peri/request sess "/accession/" :params params)]
    response))

(def sortable-keys
  ["code" "taxon" "provenance" "received" "supplier" "accessioned"
   "received-as" "quantity-received" "created" "updated"])

(deftest test-every-sort-answers
  (tf/testing "every sortable column, both ways, is valid SQL"
    (fixtures)
    (fn [{:keys [user]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")]
        (doseq [k sortable-keys dir ["asc" "desc"]]
          (is (= 200 (:status (get-page sess {:sort k :dir dir}))) (str k " " dir)))))))

(deftest test-sort-orders-rows
  (tf/testing "received, newest first, nulls last"
    (assoc (fixtures)
           [::accession.i/factory :key/newer] {:db *db* :taxon (ig/ref :key/taxon)}
           [::accession.i/factory :key/undated] {:db *db* :taxon (ig/ref :key/taxon)})
    (fn [{:keys [user accession newer undated]}]
      (jdbc.sql/update! *db* :accession {:date_received "2020-01-01"} {:id (:accession/id accession)})
      (jdbc.sql/update! *db* :accession {:date_received "2024-01-01"} {:id (:accession/id newer)})
      (jdbc.sql/update! *db* :accession {:date_received nil} {:id (:accession/id undated)})
      (let [sess (app.test/login (:user/email user) "testpassword123")
            codes (app.test/first-cells (app.test/parse-body (get-page sess {:sort "received" :dir "desc"})))
            expected (mapv :accession/code [newer accession undated])]
        (is (= expected (filterv (set expected) codes)))))))

(deftest test-sorted-header-and-next-page
  (tf/testing "the sorted header is marked and paging keeps the sort"
    (fixtures)
    (fn [{:keys [user]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            body (app.test/parse-body (get-page sess {:sort "received" :dir "desc" :page-size 1}))]
        (is (= "descending" (.attr (.selectFirst body "th[aria-sort]") "aria-sort")))
        (when-let [prefetch (.selectFirst body "tr.spl-prefetch")]
          (is (re-find #"sort=received" (.attr prefetch "hx-get"))))))))

(deftest test-chosen-columns
  (tf/testing "a saved choice shows an extra column and turns shedding off"
    (fixtures)
    (fn [{:keys [user]}]
      (user.i/set-list-columns! *db* (:user/id user) :accession {:supplier true :provenance false})
      (let [sess (app.test/login (:user/email user) "testpassword123")
            body (app.test/parse-body (get-page sess {}))
            headers (mapv #(.text %) (.select body "thead th:not(.spl-col--picker)"))]
        (is (some #{"Supplier"} headers))
        (is (not (some #{"Provenance"} headers)))
        (is (nil? (.selectFirst body "[class*=spl-shed]")))
        (is (some? (.selectFirst body "thead th.spl-col--picker button")))))))

(deftest test-toolbar-refinement-keeps-the-sort
  (tf/testing "typing more keeps the sort and pushes it"
    (fixtures)
    (fn [{:keys [user]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            response (get-page sess {:q "querc"}
                               :headers {"hx-request" "true"
                                         "hx-trigger" "list-toolbar"
                                         "hx-current-url" "http://localhost/accession/?q=quer&sort=received&dir=desc"})]
        (is (re-find #"sort=received" (get-in response [:headers "HX-Push-Url"])))))))

(deftest test-joining-filter-with-supplier-column
  (tf/testing "a filter that joins, with the supplier column visible and sorted"
    (fixtures)
    (fn [{:keys [user taxon]}]
      (user.i/set-list-columns! *db* (:user/id user) :accession {:supplier true})
      (let [contact-id (:contact/id (contact.i/create! *db* {:name "Zorbax"}))
            acc (accession.i/create! *db* {:code "ZZ.1"
                                           :taxon-id (:taxon/id taxon)
                                           :supplier-contact-id contact-id})]
        (try
          (let [sess (app.test/login (:user/email user) "testpassword123")
                response (get-page sess {:q "supplier:Zorbax" :sort "supplier" :dir "asc"})]
            (is (= 200 (:status response)))
            (is (some #(.startsWith ^String % "Supplier")
                      (map #(.text %) (.select (app.test/parse-body response) "thead th")))))
          (finally
            (jdbc.sql/delete! *db* :accession {:id (:accession/id acc)})
            (jdbc.sql/delete! *db* :contact {:id contact-id})))))))

(defn- rows-partial
  "The infinite-scroll response. Its <tr>s are parsed inside a table, where
  they belong."
  [sess]
  (let [{:keys [response]} (peri/request sess "/accession/" :params {:rows "1"})]
    (Jsoup/parse (str "<table><tbody>" (:body response) "</tbody></table>"))))

(deftest test-only-an-editor-can-select-rows
  (tf/testing "the select column and bulk bar are an editor's; a reader sees neither"
    (assoc (fixtures)
           [::user.i/factory :key/reader] {:db *db* :password "testpassword123" :role :reader})
    (fn [{:keys [user reader]}]
      (let [reader-page (list-page reader)
            editor-page (list-page user)
            as-reader (app.test/login (:user/email reader) "testpassword123")
            as-editor (app.test/login (:user/email user) "testpassword123")]
        (is (some? (.selectFirst reader-page "tr.spl-row")) "the reader sees the rows")
        (is (nil? (.selectFirst reader-page "td.spl-col--select")))
        (is (nil? (.selectFirst reader-page ".spl-bulk-bar")))
        (is (nil? (.selectFirst (rows-partial as-reader) "td.spl-col--select")))
        (is (some? (.selectFirst editor-page "tr.spl-row td.spl-col--select input[data-select-row]")))
        (is (some? (.selectFirst editor-page ".spl-bulk-bar")))
        (is (some? (.selectFirst (rows-partial as-editor)
                                 "tr.spl-row td.spl-col--select input[data-select-row]")))))))

(deftest test-collection-fields-filter-the-list
  (tf/testing "country:, province:, collector: and collected: search the collection"
    {[::user.i/factory :key/user] {:db *db* :password "testpassword123" :role :editor}
     [::taxon.i/factory :key/taxon] {:db *db*}
     [::accession.i/factory :key/belize] {:db *db* :taxon (ig/ref :key/taxon)}
     [::accession.i/factory :key/panama] {:db *db* :taxon (ig/ref :key/taxon)}
     [::coll.i/factory :key/belize-collection] {:db *db* :accession (ig/ref :key/belize)
                                                :country "Belize" :province "Cayo"
                                                :collector "Ada Lovelace" :collected-date "2021-05-01"}
     [::coll.i/factory :key/panama-collection] {:db *db* :accession (ig/ref :key/panama)
                                                :country "Panama" :province "Colón"
                                                :collector "Grace Hopper" :collected-date "2019-03-01"}}
    (fn [{:keys [user belize panama]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            codes (fn [q]
                    (-> (peri/request sess "/accession/" :params {:q q})
                        :response app.test/parse-body app.test/first-cells set))]
        (doseq [q ["country:Belize" "province:Cayo" "collector:Lovelace" "collected:>=2020-01-01"]]
          (let [found (codes q)]
            (is (contains? found (:accession/code belize)) q)
            (is (not (contains? found (:accession/code panama))) q)))))))

(deftest test-collection-and-supplier-filters-combine
  (tf/testing "the collection join does not collide with the supplier's alias"
    (fixtures)
    (fn [{:keys [user]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            {:keys [response]} (peri/request sess "/accession/" :params {:q "supplier:Nobody country:Belize"})]
        (is (= 200 (:status response)))))))

(defn- page [user path params]
  (let [sess (app.test/login (:user/email user) "testpassword123")]
    (-> (peri/request sess path :params params) :response :body Jsoup/parse)))

(deftest test-map-view
  (tf/testing "view=map renders the map instead of the table"
    (merge (fixtures)
           {[::coll.i/factory :key/collection] {:db *db* :accession (ig/ref :key/accession)
                                                :geo-coordinates {:lat 17.25 :lng -88.77 :srid 4326}}})
    (fn [{:keys [user accession]}]
      (let [q (str "id:" (:accession/id accession))
            body (page user "/accession/" {:q q :view "map"})
            el (.selectFirst body "sepal-map#accession-map")]
        (is (nil? (.selectFirst body "table.spl-table")))
        (is (some? el))
        (is (= "true" (.attr el "hx-preserve")))
        (is (= "accession-map-src" (.attr el "data-src-from")))
        (is (re-find #"\"mode\":\"style-url\"" (.attr el "data-basemap")))
        (is (= (str "/accession/map/?q=id%3A" (:accession/id accession))
               (.attr (.selectFirst body "#accession-map-src") "data-src")))
        (is (= "1 of 1 results have coordinates"
               (.text (.selectFirst body ".spl-map-status"))))))))

(deftest test-map-view-keeps-view-when-the-sort-is-carried
  (tf/testing "a search from the map view pushes a URL that stays on the map"
    (fixtures)
    (fn [{:keys [user]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")
            response (get-page sess {:q "querc" :view "map"}
                               :headers {"hx-request" "true"
                                         "hx-trigger" "list-toolbar"
                                         "hx-current-url" "http://localhost/accession/?q=quer&sort=received&dir=desc&view=map"})
            pushed (get-in response [:headers "HX-Push-Url"])]
        (is (re-find #"sort=received" pushed))
        (is (re-find #"view=map" pushed))))))

(deftest test-view-toggle
  (tf/testing "the toolbar offers List and Map, and the list has no map"
    (fixtures)
    (fn [{:keys [user]}]
      (let [body (page user "/accession/" {})]
        (is (= ["List" "Map"] (mapv #(.text %) (.select body ".spl-segmented button"))))
        (is (some? (.selectFirst body "input[type=hidden][name=view][disabled]"))
            "the list's own URL does not grow a view parameter")
        (is (nil? (.selectFirst body "sepal-map")))))))

(deftest test-map-turned-off
  (tf/testing "with the map off there is no toggle, and view=map shows the list"
    (fixtures)
    (fn [{:keys [user]}]
      (app.test/with-features-off *db* [:map]
        #(let [body (page user "/accession/" {:view "map"})]
           (is (nil? (.selectFirst body ".spl-segmented")))
           (is (nil? (.selectFirst body "sepal-map")))
           (is (some? (.selectFirst body "table.spl-table"))))))))
