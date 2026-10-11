(ns sepal.app.routes.accession.panel
  "Resource panel content for accessions.
   Displays accession summary, statistics, linked resources, and activity."
  (:require [clojure.string :as str]
            [sepal.accession.interface :as accession.i]
            [sepal.accession.interface.permission :as accession.perm]
            [sepal.accession.interface.spec :as accession.spec]
            [sepal.activity.interface :as activity.i]
            [sepal.app.authorization :as authz]
            [sepal.app.datetime :as datetime]
            [sepal.app.html :as html]
            [sepal.app.routes.accession.detail.shared :as accession.shared]
            [sepal.app.routes.accession.form :as accession.form]
            [sepal.app.routes.accession.routes :as accession.routes]
            [sepal.app.routes.contact.routes :as contact.routes]
            [sepal.app.routes.location.routes :as location.routes]
            [sepal.app.routes.material.routes :as material.routes]
            [sepal.app.routes.propagation.shared :as propagation.shared]
            [sepal.app.routes.taxon.routes :as taxon.routes]
            [sepal.app.ui.location-path :as location-path]
            [sepal.app.ui.notes :as ui.notes]
            [sepal.app.ui.propagations :as ui.propagations]
            [sepal.app.ui.resource-panel :as panel]
            [sepal.app.ui.resource-panel.external-links :as external-links]
            [sepal.app.ui.taxon-name :as taxon-name]
            [sepal.collection.interface :as coll.i]
            [sepal.collection.interface.datum :as datum]
            [sepal.contact.interface :as contact.i]
            [sepal.i18n.interface :refer [format-number tr trc]]
            [sepal.material.interface :as mat.i]
            [sepal.note.interface :as note.i]
            [sepal.propagation.interface :as propagation.i]
            [sepal.taxon.interface :as taxon.i]
            [zodiac.core :as z]))

(defn- datum-name
  "The short name of an SRID's datum, such as \"NAD 83\"."
  [srid]
  (some (fn [[id label]] (when (= id srid) (first (str/split label #" - "))))
        datum/datum-options))

(defn- metres
  "`value` metres, with `accuracy` as ± when there is one."
  [value accuracy]
  (str (tr "%1 m" (format-number value))
       (when accuracy (str " " (tr "± %1 m" (format-number accuracy))))))

(defn- coordinates
  "Latitude and longitude as recorded, naming the datum when it is not WGS 84."
  [{:keys [lat lng srid]} uncertainty]
  (str lat ", " lng
       (when (and srid (not= srid datum/default-srid))
         (str " (" (or (datum-name srid) (str "EPSG:" srid)) ")"))
       (when uncertainty (str " " (tr "± %1 m" (format-number uncertainty))))))

(defn- collection-fields [collection]
  (let [{:collection/keys [collector collectors-code collected-date country province
                           locality habitat geo-coordinates geo-uncertainty
                           elevation elevation-accuracy]} collection]
    [{:label (tr "Collector") :value collector}
     {:label (tr "Collector's Number") :value collectors-code}
     {:label (tr "Collection Date") :value (datetime/format-date collected-date)}
     {:label (tr "Country") :value country}
     {:label (tr "Province/State") :value province}
     {:label (tr "Locality") :value locality}
     {:label (tr "Habitat") :value habitat}
     {:label (tr "Coordinates")
      :value (when geo-coordinates (coordinates geo-coordinates geo-uncertainty))}
     {:label (tr "Elevation") :value (when elevation (metres elevation elevation-accuracy))}]))

(defn panel-content
  "Render the accession panel content.

   Options:
   - :accession      - The accession map
   - :taxon          - The associated taxon map
   - :supplier       - Optional supplier contact map
   - :intended-location - Optional location its material is meant for
   - :collection     - Optional collection record
   - :stats          - Map with :material-count
   - :notes          - Recent notes for this accession
   - :note-count     - Total note count
   - :activities     - Recent activities for this accession
   - :activity-count - Total activity count
   - :timezone       - Timezone string for formatting timestamps
   - :on-close       - Optional close handler (for list page)"
  [& {:as opts}]
  (let [{:keys [accession taxon supplier intended-location collection stats notes note-count
                activities activity-count timezone on-close actions
                propagations origin origin-parent type-labels status-labels]}
        (merge (:panel-data opts) opts)
        {:accession/keys [id code provenance-type received-type quantity-received
                          date-received date-accessioned]} accession
        {:keys [material-count]} stats
        sci-name (:taxon/name taxon)
        ;; A collection record can exist with every field empty.
        collected (filter :value (when collection (collection-fields collection)))]
    (panel/panel-container
      :children
      (list
        ;; Header
        (panel/panel-header
          :title code
          :subtitle (when taxon (taxon-name/render sci-name))
          :on-close on-close
          :actions actions)

        ;; Summary section
        (panel/collapsible-section
          :title (tr "Summary")
          :children
          (panel/summary-section
            :fields [{:label (trc "accession" "Code") :value code}
                     {:label (tr "Taxon")
                      :value (when taxon
                               [:a {:href (z/url-for taxon.routes/detail {:id (:taxon/id taxon)})
                                    :class "spl-link"}
                                (taxon-name/render sci-name)])}
                     {:label (tr "Provenance") :value (accession.form/enum-label accession.spec/provenance-type-labels provenance-type)}
                     {:label (tr "Supplier")
                      :value (when supplier
                               [:a {:href (z/url-for contact.routes/detail {:id (:contact/id supplier)})
                                    :class "spl-link"}
                                (:contact/name supplier)])}
                     {:label (tr "Intended location")
                      :value (when intended-location
                               [:a {:href (z/url-for location.routes/detail
                                                     {:id (:location/id intended-location)})
                                    :class "spl-link"}
                                (location-path/markup (:location/path intended-location))])}
                     {:label (tr "Received as")
                      :value (accession.form/enum-label accession.spec/received-type-labels received-type)}
                     {:label (tr "Quantity received") :value quantity-received}
                     {:label (tr "Date received") :value (datetime/format-date date-received)}
                     {:label (tr "Date accessioned") :value (datetime/format-date date-accessioned)}]))

        ;; Where and how it was collected
        (panel/collapsible-section
          :title (tr "Collection")
          :disabled? (empty? collected)
          :empty-label (trc "empty section" "none")
          :children
          (panel/summary-section :fields collected))

        ;; Statistics section
        (panel/collapsible-section
          :title (tr "Statistics")
          :count material-count
          :disabled? (zero? (or material-count 0))
          :empty-label (trc "empty section" "none")
          :children
          (panel/statistics-section
            :stats [{:label (tr "Material")
                     :value material-count
                     :href (z/url-for material.routes/index nil {:accession-id id})}]))

        ;; Notes section
        (panel/collapsible-section
          :title (tr "Notes")
          :count note-count
          :disabled? (zero? (or note-count 0))
          :empty-label (trc "empty section" "none")
          :default-open? false
          :children
          (ui.notes/panel-section
            :notes notes
            :note-count note-count
            :timezone timezone
            :more-url (z/url-for accession.routes/detail-notes {:id id})))

        ;; External links section
        (panel/collapsible-section
          :title (tr "External Links")
          :children
          (external-links/taxonomic-links-section
            :taxon-name sci-name
            :wfo-taxon-id (:taxon/wfo-taxon-id taxon)))

        ;; Propagations off this accession without a named plant, and the one
        ;; that produced the accession itself.
        (ui.propagations/panel-section
          :propagations propagations
          :origin origin
          :origin-parent origin-parent
          :type-labels type-labels
          :status-labels status-labels
          :empty-label (tr "nothing grown from this accession"))

        ;; Activity section
        (panel/collapsible-section
          :title (tr "Activity")
          :count activity-count
          :disabled? (zero? (or activity-count 0))
          :empty-label (trc "empty section" "none")
          :default-open? false
          :children
          (panel/activity-section
            :activities activities
            :total-count activity-count
            :timezone timezone))))))

(defn fetch-panel-data
  "Fetch all data needed for the accession panel.
   Returns a map with :accession, :taxon, :supplier, :intended-location,
   :collection, :stats, :notes,
   :note-count, :activities, :activity-count."
  [db accession]
  (let [accession-id (:accession/id accession)
        taxon (when-let [taxon-id (:accession/taxon-id accession)]
                (taxon.i/get-by-id db taxon-id))
        supplier (when-let [supplier-id (:accession/supplier-contact-id accession)]
                   (contact.i/get-by-id db supplier-id))
        intended-location (location-path/location db (:accession/intended-location-id accession))
        collection (coll.i/get-by-accession-id db accession-id)
        material-count (mat.i/count-by-accession-id db accession-id)
        notes (take 3 (note.i/get-for-resource db :accession accession-id))
        note-count (note.i/count-for-resource db :accession accession-id)
        activities (activity.i/get-by-resource db
                                               :resource-type :accession
                                               :resource-id accession-id
                                               :limit 5)
        activity-count (activity.i/count-by-resource db
                                                     :resource-type :accession
                                                     :resource-id accession-id)
        ;; Only the propagations that did not name a plant: one taken from an
        ;; individual shows on that material's panel instead, so the same
        ;; batch is not listed twice under one accession.
        propagations (filter #(nil? (:propagation/parent-material-id %))
                             (propagation.i/list-by-parent-accession-id db accession-id))
        origin (some->> (:accession/propagation-id accession)
                        (propagation.i/get-by-id db))
        origin-parent (when origin
                        (some->> (:propagation/parent-accession-id origin)
                                 (accession.i/get-by-id db)))]
    {:accession accession
     :taxon taxon
     :supplier supplier
     :intended-location intended-location
     :collection collection
     :stats {:material-count material-count}
     :notes notes
     :note-count note-count
     :activities activities
     :activity-count activity-count
     :propagations propagations
     :origin origin
     :origin-parent origin-parent
     :type-labels (propagation.shared/type-labels db)
     :status-labels (propagation.shared/status-labels db)}))

(defn handler
  "Handler for accession panel route. Returns HTML fragment for HTMX."
  [{:keys [::z/context viewer]}]
  (let [{:keys [db resource timezone]} context
        panel-data (fetch-panel-data db resource)]
    (html/render-partial
      (panel-content
        :panel-data panel-data
        :accession (:accession panel-data)
        :taxon (:taxon panel-data)
        :supplier (:supplier panel-data)
        :intended-location (:intended-location panel-data)
        :stats (:stats panel-data)
        :notes (:notes panel-data)
        :note-count (:note-count panel-data)
        :activities (:activities panel-data)
        :activity-count (:activity-count panel-data)
        ;; Only here, not from a record page: that page already carries the
        ;; same menu in its top bar, and a second one would put a second
        ;; #delete-modal-container on the page.
        :actions (when (authz/user-has-permission? viewer accession.perm/edit)
                   (accession.shared/actions :accession resource))
        :timezone timezone))))
