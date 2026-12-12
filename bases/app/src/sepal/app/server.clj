(ns sepal.app.server
  (:require [babashka.fs :as fs]
            [dev.onionpancakes.chassis.core :as chassis]
            [integrant.core :as ig]
            [reitit.ring]
            [sepal.app.flash :as flash]
            [sepal.app.flash.category :as category]
            [sepal.app.middleware :as middleware]
            [sepal.app.routes.accession.core :as accession]
            [sepal.app.routes.activity.core :as activity]
            [sepal.app.routes.auth.accept-invitation :as accept-invitation]
            [sepal.app.routes.auth.forgot-password :as forgot-password]
            [sepal.app.routes.auth.login :as login]
            [sepal.app.routes.auth.logout :as logout]
            [sepal.app.routes.auth.reset-password :as reset-password]
            [sepal.app.routes.auth.routes :as auth.routes]
            [sepal.app.routes.contact.core :as contact]
            [sepal.app.routes.dashboard.core :as dashboard]
            [sepal.app.routes.list-columns.core :as list-columns]
            [sepal.app.routes.location.core :as location]
            [sepal.app.routes.material.core :as material]
            [sepal.app.routes.media.core :as media]
            [sepal.app.routes.observation.core :as observation]
            [sepal.app.routes.propagation.core :as propagation]
            [sepal.app.routes.settings.core :as settings]
            [sepal.app.routes.setup.core :as setup]
            [sepal.app.routes.tag.core :as tag]
            [sepal.app.routes.taxon.core :as taxon]
            [sepal.app.routes.tiles.core :as tiles]
            [sepal.database.interface :as db.i]
            [sepal.i18n.interface :refer [tr]]
            [zodiac.core :as z]
            [zodiac.ext.assets :as z.assets]
            [zodiac.ext.headers :as z.headers]
            [zodiac.ext.hot-reload :as z.hot-reload]
            [zodiac.ext.sql :as z.sql]))

(defn routes []
  ["" {:middleware [middleware/htmx-request
                    middleware/locale
                    middleware/wrap-org-settings
                    middleware/wrap-flash-messages
                    middleware/wrap-setup-required
                    middleware/require-feature
                    middleware/require-access]}
   ;; Auth routes (inlined so they're under the root middleware)
   ["/login" {:name auth.routes/login
              :permission :public
              :handler #'login/handler}]
   ["/logout" {:name auth.routes/logout
               :permission :public
               :post #'logout/handler}]
   ["/forgot-password" {:name auth.routes/forgot-password
                        :permission :public
                        :handler #'forgot-password/handler}]
   ["/reset-password" {:name auth.routes/reset-password
                       :permission :public
                       :handler #'reset-password/handler}]
   ["/accept-invitation" {:name auth.routes/accept-invitation
                          :permission :public
                          :handler #'accept-invitation/handler}]
   ;; Setup wizard routes (before app routes so setup-required middleware can redirect)
   ["/setup" (setup/routes)]
   ;; App routes
   ["/" (dashboard/routes)]
   ["/ok" {:name :ok
           :permission :public
           :handler (constantly {:status 204})}]
   ["/accession" (accession/routes)]
   ["/activity" (activity/routes)]
   ["/contact" (contact/routes)]
   ["/location" (location/routes)]
   ["/lists" (list-columns/routes)]
   ["/material" (material/routes)]
   ["/observation" (observation/routes)]
   ["/propagation" (propagation/routes)]
   ["/tag" (tag/routes)]
   ["/taxon" (taxon/routes)]
   ["/tiles" (tiles/routes)]
   ["/media" (media/routes)]
   ["/settings" (settings/routes)]])

(defmethod ig/init-key ::zodiac-sql [_ {:keys [database-path spec
                                               extension-library-path context-key]}]
  (when-not database-path
    (throw (ex-info "::zodiac-sql requires a :database-path" {:reason :missing-database-path})))
  (let [parent-dir (fs/parent database-path)]
    (when (and parent-dir (not (fs/exists? parent-dir)))
      (fs/create-dirs parent-dir))
    (db.i/init)
    (z.sql/init {:context-key context-key
                 :jdbc-options db.i/jdbc-options
                 ;; Pragmas and extensions come from sepal.database.interface, so
                 ;; every pool in the process agrees about what a Sepal database is.
                 :spec (merge spec (db.i/hikari-spec {:db-path database-path
                                                      :extension-library-path extension-library-path}))})))

(defmethod ig/init-key ::zodiac-assets [_ options]
  (z.assets/init options))

(defmethod ig/init-key ::zodiac-hot-reload [_ options]
  (when options
    (z.hot-reload/init options)))

;; CSP policy for Alpine.js and HTMX
;; - 'unsafe-eval' required for Alpine.js expression evaluation (x-show, x-bind, etc.)
;; - 'unsafe-inline' for script-src allows inline <script> tags (e.g., module imports)
;; - 'unsafe-inline' for style-src allows inline styles and x-cloak CSS
;; - 'data:' for img-src allows inline SVG data URIs
;; - 'data:' for font-src allows the woff2 subset Vite inlines into the CSS
;; TODO: Consider switching to @alpinejs/csp build and nonces to tighten CSP
(def csp-headers
  (assoc z.headers/web
         :content-security-policy
         (str "default-src 'self'; "
              "script-src 'self' 'unsafe-inline' 'unsafe-eval' http://localhost:5173; "
              "style-src 'self' 'unsafe-inline' http://localhost:5173; "
              "img-src 'self' data: blob: http://localhost:5173; "
              "font-src 'self' data: http://localhost:5173; "
              "connect-src 'self' https: ws://localhost:5173")))

(defn- error-response
  "What an unhandled exception answers with. zodiac's exception middleware has
  already logged it with the request's URI. The client never sees the
  exception: its message and stack name classes, paths and data that are no
  business of a browser's. A page request gets a plain page; an htmx request
  gets the message as a banner, which page.ts applies out of band.

  This runs outside the app's middleware, so there is no locale or router to
  render a full page with."
  [_exception request]
  (let [message (tr "Something went wrong, and it has been logged. Try again, or reload the page.")]
    {:status 500
     :headers {"Content-Type" "text/html; charset=utf-8"}
     :body (chassis/html
             (if (= "true" (get-in request [:headers "hx-request"]))
               (flash/banner-oob [{:text message :category category/error}])
               [chassis/doctype-html5
                [:html
                 [:head [:meta {:charset "utf-8"}] [:title (tr "Something went wrong")]]
                 [:body [:p message]]]]))}))

;; A garden is an app behind a login, so search engines are asked to leave it
;; out of their results. All a crawler can reach is the sign-in pages, and
;; listing those would only reveal which gardens use Sepal. A robots.txt that
;; disallowed crawling would stop a crawler from ever seeing this header.
(def response-headers
  (assoc csp-headers :x-robots-tag "noindex, nofollow"))

(defmethod ig/init-key ::zodiac [_ {:keys [extensions] :as options}]
  (let [extensions (-> extensions
                       (conj (z.headers/init {:headers response-headers}))
                       (->> (filterv some?)))]
    (z/start (merge options
                    {:routes #'routes
                     :extensions extensions
                     :error-handlers {Exception error-response}}))))

(defmethod ig/halt-key! ::zodiac [_ zodiac]
  (z/stop zodiac))
