(ns sepal.app.ui.base
  (:require [sepal.app.html :as html]
            [sepal.i18n.interface :as i18n]))

(defn html [content & {:keys [title]}]
  [:html {:lang (some-> (or i18n/*locale* "en") (.replace "_" "-"))}
   [:head
    [:meta {:charset "utf-8"}]
    [:meta {:http-equiv "x-ua-compatible" :content "ie=edge"}]
    [:title (or title "Sepal")]
    [:meta {:name "description" :content ""}]
    [:meta {:name "viewport" :content "width=device-width, initial-scale=1"}]
    [:link {:rel "icon"
            :type "image/svg+xml"
            :href (html/static-url "app/ui/img/favicon.svg")}]
    [:style "[x-cloak] {display: none !important;}"]
    [:link {:rel "stylesheet"
            :href (html/static-url "app/css/main.css")}]
    ;; See https://stackoverflow.com/questions/21147149/flash-of-unstyled-content-fouc-in-firefox-only-is-ff-slow-renderer
    [:script "var PREVENT_FUOC_ON_FIREFOX"]]
   [:body {:hx-ext "morph"
           :hx-swap "morph"}
    content]])
