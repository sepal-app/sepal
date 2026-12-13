(ns sepal.app.css.tokens-test
  "The design tokens are the single source of colour for the app, and two of
   them were adopted from the marketing site with contrast failures. These tests
   read the stylesheet itself, so a change that breaks WCAG breaks the build."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(def ^:private token-resource "sepal/app/css/tokens.css")
(def ^:private component-resource "sepal/app/css/components.css")

(defn tokens
  "Parse `--name: #RRGGBB;` pairs out of the token stylesheet."
  []
  (let [r (io/resource token-resource)]
    (assert (some? r) (str "missing " token-resource " on the classpath"))
    (into {}
          (map (fn [[_ k v]] [k (str/lower-case v)]))
          (re-seq #"--([a-z0-9-]+):\s*(#[0-9A-Fa-f]{6})\s*;" (slurp r)))))

(defn- channel [c]
  (let [c (/ (double c) 255.0)]
    (if (<= c 0.04045)
      (/ c 12.92)
      (Math/pow (/ (+ c 0.055) 1.055) 2.4))))

(defn relative-luminance [hex]
  (let [[r g b] (map #(Integer/parseInt (subs hex % (+ % 2)) 16) [1 3 5])]
    (+ (* 0.2126 (channel r))
       (* 0.7152 (channel g))
       (* 0.0722 (channel b)))))

(defn contrast
  "WCAG 2.x contrast ratio between two #rrggbb colours."
  [a b]
  (let [la (relative-luminance a)
        lb (relative-luminance b)
        hi (max la lb)
        lo (min la lb)]
    (/ (+ hi 0.05) (+ lo 0.05))))

(deftest test-contrast-helper-is-correct
  (testing "black on white is 21:1, the maximum"
    (is (< 20.99 (contrast "#000000" "#ffffff") 21.01)))
  (testing "a colour against itself is 1:1"
    (is (< 0.99 (contrast "#0f6b5c" "#0f6b5c") 1.01))))

(deftest test-text-tokens-meet-aaa
  (testing "every text token clears 7:1 on every surface it is used on"
    (let [t (tokens)]
      (doseq [text ["color-text" "color-text-table" "color-text-nav"
                    "color-text-soft" "color-text-muted" "color-text-dim"
                    "color-brand"]
              surface ["color-page" "color-surface" "color-surface-alt"]]
        (let [fg (get t text)
              bg (get t surface)]
          (is (some? fg) (str "missing token --" text))
          (is (some? bg) (str "missing token --" surface))
          (when (and fg bg)
            (let [r (contrast fg bg)]
              (is (>= r 7.0)
                  (format "--%s on --%s is %.2f:1, needs 7" text surface r)))))))))

(deftest test-brand-on-its-own-tint-meets-aaa
  (testing "the active nav item sets brand text on brand tint"
    (let [t (tokens)
          r (contrast (get t "color-brand") (get t "color-brand-tint"))]
      (is (>= r 7.0) (format "brand on brand-tint is %.2f:1, needs 7" r)))))

(deftest test-control-boundaries-meet-non-text-minimum
  (testing "WCAG 1.4.11 requires 3:1 for the boundary of a UI component"
    (let [t (tokens)]
      (doseq [border ["color-control" "color-field"]]
        (let [c (get t border)]
          (is (some? c) (str "missing token --" border))
          (when c
            (doseq [surface ["color-page" "color-surface" "color-surface-alt"]]
              (let [r (contrast c (get t surface))]
                (is (>= r 3.0)
                    (format "--%s on --%s is %.2f:1, needs 3.0"
                            border surface r))))))))))

(deftest test-semantic-badge-colours-meet-aaa
  (testing "each badge foreground clears AAA on its own background"
    (let [t (tokens)]
      (doseq [[fg bg] [["color-ok" "color-ok-bg"]
                       ["color-info" "color-info-bg"]
                       ["color-warning" "color-warning-bg"]
                       ["color-danger" "color-danger-bg"]
                       ["color-neutral" "color-neutral-bg"]]]
        (let [f (get t fg)
              b (get t bg)]
          (is (some? f) (str "missing token --" fg))
          (is (some? b) (str "missing token --" bg))
          (when (and f b)
            (let [r (contrast f b)]
              (is (>= r 7.0)
                  (format "--%s on --%s is %.2f:1, needs 7" fg bg r)))))))))

(deftest test-banner-text-meets-aaa
  (testing "a banner sets white text on the status colour"
    (let [t (tokens)]
      (doseq [fill ["color-ok" "color-info" "color-warning" "color-danger"
                    "color-neutral"]]
        (let [c (get t fill)]
          (is (some? c) (str "missing token --" fill))
          (when c
            (let [r (contrast "#ffffff" c)]
              (is (>= r 7.0)
                  (format "white on --%s is %.2f:1, needs 7" fill r)))))))))

(deftest test-map-points-meet-non-text-minimum
  (testing "a map point is outlined in white and needs 3:1 against it"
    (let [t (tokens)]
      (doseq [point ["color-map-wild" "color-map-not-wild" "color-map-unknown"]]
        (let [c (get t point)]
          (is (some? c) (str "missing token --" point))
          (when c
            (let [r (contrast c "#ffffff")]
              (is (>= r 3.0)
                  (format "--%s on white is %.2f:1, needs 3.0" point r)))))))))

(def ^:private retired-values
  "Every colour the palette used before the current one, keyed by the token
   that held it. Values that did not change are not listed."
  {"color-brand" "#0f6b5c"
   "color-brand-hover" "#0a4a40"
   "color-brand-tint" "#e4f1ee"
   "color-page" "#fbfcfb"
   "color-surface-alt" "#f6f9f8"
   "color-text" "#12211e"
   "color-text-table" "#2c3e39"
   "color-text-nav" "#3b4b47"
   "color-text-soft" "#4a5c57"
   "color-text-muted" "#5c6e69"
   "color-text-dim" "#627771"
   "color-hairline" "#f3f6f5"
   "color-border-light" "#eef2f1"
   "color-border" "#e3e8e6"
   "color-control" "#7f9a91"
   "color-field" "#679f92"
   "color-ok" "#1d6b45"
   "color-ok-bg" "#e3f1e9"
   "color-info" "#1b5a78"
   "color-info-bg" "#e2eef4"
   "color-warning" "#7a4b0e"
   "color-warning-bg" "#fbf1de"
   "color-danger" "#8c2f26"
   "color-danger-bg" "#f6e7e5"
   "color-neutral" "#4a5c57"
   "color-neutral-bg" "#eef2f1"
   "color-map-unknown" "#1baf7a"})

(deftest test-no-token-takes-a-retired-value
  (testing "a merge that brings the old palette back fails here, whichever
            token it reverts and whichever token the old value lands on"
    (let [t (tokens)]
      (doseq [[token old] retired-values
              [name value] t]
        (is (not= old value)
            (format "--%s is %s, the retired value of --%s" name value token))))))

(deftest test-failing-tokens-are-gone
  (testing "the two tokens inherited from marketing/site.css that fail AA for
            small text must not exist, not merely go unused"
    (let [t (tokens)]
      (is (nil? (get t "color-text-faint"))
          "--color-text-faint (#7D908B) is 3.28:1 and fails at 12px")
      (is (not-any? #(= "#9aaca7" %) (vals t))
          "#9AACA7 is 2.31:1 and fails everything"))))

(defn- hex->channels [hex]
  (mapv #(Integer/parseInt (subs hex % (+ % 2)) 16) [1 3 5]))

(deftest test-shadows-are-tinted-with-the-text-colour
  (testing "every rgb(R G B / a) shadow in components.css is the text colour,
            so shadows read as the ink rather than a second grey"
    (let [text (hex->channels (get (tokens) "color-text"))
          css (slurp (io/resource component-resource))
          shadows (->> (re-seq #"rgb\((\d+) (\d+) (\d+) /" css)
                       (map (fn [[_ r g b]]
                              [(Integer/parseInt r)
                               (Integer/parseInt g)
                               (Integer/parseInt b)]))
                       (remove #{[255 255 255]}))]
      (is (seq shadows) "no rgb() shadows found in components.css")
      (doseq [c shadows]
        (is (= text c)
            (format "shadow rgb(%d %d %d) is not the text colour rgb(%d %d %d)"
                    (c 0) (c 1) (c 2) (text 0) (text 1) (text 2)))))))
