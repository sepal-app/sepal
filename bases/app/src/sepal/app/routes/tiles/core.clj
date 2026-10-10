(ns sepal.app.routes.tiles.core
  (:require [sepal.accession.interface.permission :as accession.perm]
            [sepal.app.routes.tiles.routes :as routes]
            [sepal.app.routes.tiles.tile :as tile]))

(defn routes []
  ["/:z/:x/:y" {:name routes/tile
                :feature :map
                ;; The map is drawn on the accession list, for whoever can read it.
                :permission accession.perm/view
                :get #'tile/handler}])
