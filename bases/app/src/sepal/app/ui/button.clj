(ns sepal.app.ui.button
  "Buttons and button-shaped links.

  Every colour comes from the tokens, so the brand green is the only accent
  a button can carry."
  (:require [sepal.app.html :as html]
            [sepal.app.ui.tooltip :as tooltip]))

(defn button [& {:keys [type text class]}]
  [:button {:class (or class "spl-btn spl-btn--primary")
            :type (or type "button")}
   text])

(defn link [& {:keys [text href class]}]
  [:a {:class (or class "spl-btn spl-btn--primary")
       :href (or href "#")}
   text])

(defn icon-button
  "An icon-only button with its label as `aria-label` and a tooltip.
  `danger?` gives it the danger hover, for a destructive action."
  [& {:keys [icon label danger? attrs]}]
  (tooltip/wrap
    [:button (merge {:type "button"
                     :class (html/attr "spl-icon-btn" (when danger? "spl-icon-btn--danger"))
                     :aria-label label}
                    attrs)
     icon]
    label))
