(ns sepal.app.routes.accession.map
  "The accession list's search as points: one per accession whose collection
  has coordinates, in WGS-84."
  (:require [lambdaisland.uri :as uri]
            [sepal.app.basemap :as basemap]
            [sepal.app.features :as features]
            [sepal.app.json :as json]
            [sepal.app.routes.accession.routes :as accession.routes]
            [sepal.database.interface :as db.i]
            [sepal.i18n.interface :as i18n :refer [N_ format-number tr]]
            [sepal.search.interface :as search.i]
            [sepal.spatial.interface :as spatial.i]
            [zodiac.core :as z]))

(def ^:private geo
  (spatial.i/transform :col.geo_coordinates spatial.i/default-srid))

(defn statement
  "The search `ast` over accessions whose collection has coordinates."
  [ast timezone]
  (let [base {:select [[(spatial.i/x geo) :map__lng]
                       [(spatial.i/y geo) :map__lat]
                       [(spatial.i/srid :col.geo_coordinates) :map__srid]
                       [:col.geo_uncertainty :map__uncertainty]
                       [:col.elevation :map__elevation]
                       [:col.country :map__country]
                       [:col.province :map__province]
                       [:col.locality :map__locality]
                       [:col.collector :map__collector]
                       [:col.collected_date :map__collected_date]
                       [:a.id :map__accession_id]
                       [:a.code :map__accession_code]
                       [:a.provenance_type :map__provenance]
                       [:t.name :map__taxon_name]]
              :from [[:accession :a]]
              :join [[:taxon :t] [:= :t.id :a.taxon_id]
                     [:collection :col] [:= :col.accession_id :a.id]]}
        stmt (search.i/compile-query :accession ast base {:timezone timezone})
        located [:is-not :col.geo_coordinates nil]]
    ;; compile-query sets :where from the search alone.
    (update stmt :where #(if % [:and located %] located))))

(defn category
  "Which colour a point is drawn in."
  [provenance]
  (case provenance
    "wild" "wild"
    ("cultivated" "not_wild" "purchase") "not-wild"
    "unknown"))

(defn- row->feature [row]
  (spatial.i/feature
    (spatial.i/point-geometry (:map/lng row) (:map/lat row))
    {:id (:map/accession-id row)
     :code (:map/accession-code row)
     :taxon (:map/taxon-name row)
     :category (category (:map/provenance row))
     :uncertainty (:map/uncertainty row)
     :elevation (:map/elevation row)
     :country (:map/country row)
     :province (:map/province row)
     :locality (:map/locality row)
     :collector (:map/collector row)
     :collected-date (:map/collected-date row)
     :srid (:map/srid row)
     :panel-url (z/url-for accession.routes/panel {:id (:map/accession-id row)})}))

(defn handler [{:keys [::z/context query-params]}]
  (let [{:keys [db timezone]} context
        ast (features/parse-search (get query-params "q" ""))
        rows (db.i/execute-bounded! db (statement ast timezone))]
    (json/json-response (spatial.i/feature-collection (map row->feature rows)))))

(def ^:private src-id "accession-map-src")

(def ^:private categories
  [["wild" (N_ "Wild")]
   ["not-wild" (N_ "Not wild")]
   ["unknown" (N_ "Unknown")]])

(defn- data-url [q]
  (str (z/url-for accession.routes/map-data)
       (when (seq q) (str "?" (uri/map->query-string {:q q})))))

(defn view
  "The map in place of the table. The map element is preserved across
  searches; the hidden element beside it carries each search's data URL."
  [& {:keys [q total located basemap]}]
  [:div {:class "spl-map-view"}
   [:div {:class "spl-map-bar"}
    [:p {:class "spl-map-status"}
     ;; i18n: %1 is how many of the search's results have collection coordinates, %2 how many results there are, as in "312 of 1,040 results have coordinates"
     (tr "%1 of %2 results have coordinates" (format-number located) (format-number total))]
    [:ul {:class "spl-map-key" :aria-label (tr "Provenance")}
     (for [[category label] categories]
       [:li [:span {:class (str "spl-map-swatch spl-map-swatch--" category)}] (tr label)])]]
   [:div {:id src-id :hidden true :data-src (data-url q)}]
   [:sepal-map {:id "accession-map"
                :class "spl-map"
                :hx-preserve "true"
                :data-src-from src-id
                :data-basemap (json/js (basemap/client-settings basemap i18n/*locale*))
                :data-map-label (tr "Map")
                :data-satellite-label (tr "Satellite")}]])

(defn view-toggle
  "List and Map, inside the toolbar form. The hidden field carries the choice
  with every search, and is disabled for the list so its URL stays as it was."
  [view]
  [:div {:class "spl-segmented"
         :role "group"
         :aria-label (tr "View")
         :x-data (str "{ view: '" view "' }")}
   [:input {:type "hidden"
            :name "view"
            :value view
            :disabled (= "list" view)
            :x-bind:value "view"
            :x-bind:disabled "view === 'list'"}]
   (for [[value label] [["list" (tr "List")] ["map" (tr "Map")]]]
     [:button {:type "button"
               :aria-pressed (str (= value view))
               :x-bind:aria-pressed (str "view === '" value "'")
               :x-on:click (str "view = '" value "'; $nextTick(() => $el.form.requestSubmit())")}
      label])])
