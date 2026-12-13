(ns sepal.app.ui.form-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [dev.onionpancakes.chassis.core :as chassis]
            [sepal.app.routes.taxon.detail.synonyms :as synonyms]
            [sepal.app.ui.button :as button]
            [sepal.app.ui.form :as form]
            [sepal.app.ui.page :as page]
            [sepal.app.ui.tag :as tag]
            [zodiac.core :as z])
  (:import [org.jsoup Jsoup]))

(defn- parse [hiccup] (Jsoup/parseBodyFragment (chassis/html hiccup)))

(deftest test-input-has-a-programmatic-label
  (testing "a single control needs <label for>, not a fieldset and legend —
            a legend labels a group, and nothing referenced it anyway"
    (let [body (parse (form/input-field :name "code" :label "Code"))
          input (.selectFirst body "input")
          label (.selectFirst body "label")]
      (is (some? input))
      (is (some? label))
      (is (= (.attr input "id") (.attr label "for"))
          "the label points at the input it labels")
      (is (= "Code" (str/trim (.text label)))))))

(deftest test-help-text-is-referenced-by-the-input
  (let [body (parse (form/input-field :name "code" :label "Code"
                                      :help "Must be unique."))
        input (.selectFirst body "input")
        help (.selectFirst body ".spl-help")]
    (is (some? help))
    (is (str/includes? (.attr input "aria-describedby") (.attr help "id"))
        "help text is announced with the field, not orphaned beside it")))

(deftest test-errors-mark-the-input-invalid
  (let [body (parse (form/input-field :name "code" :label "Code"
                                      :errors ["must not be blank"]))
        input (.selectFirst body "input")]
    (is (= "true" (.attr input "aria-invalid")))
    (is (str/includes? (.attr input "aria-describedby") "code-errors")
        "the error list is announced with the field")))

(deftest test-no-errors-means-no-invalid-flag
  (let [body (parse (form/input-field :name "code" :label "Code"))
        input (.selectFirst body "input")]
    (is (not= "true" (.attr input "aria-invalid")))))

(deftest test-required-is-marked-both-ways
  (let [body (parse (form/input-field :name "code" :label "Code" :required true))
        input (.selectFirst body "input")]
    (is (.hasAttr input "required") "the control is really required")
    (is (some? (.selectFirst body ".spl-required"))
        "and it is marked visually")))

(deftest test-section-renders-a-heading
  (let [body (parse (form/section :title "Identity"
                                  :hint "What this accession is."
                                  :children [:div "fields"]))]
    (is (= "Identity" (.text (.selectFirst body "h2, h3"))))
    (is (some? (.selectFirst body ".spl-form-section")))))

(deftest test-form-controls-emit-no-daisyui
  (let [html (str (chassis/html (form/input-field :name "a" :label "A"))
                  (chassis/html (form/textarea-field :name "b" :label "B"))
                  (chassis/html (form/enum-select "c" [:enum :x :y] nil)))]
    (doseq [cls ["input validator" "select-bordered" "textarea-bordered"
                 "fieldset" "validator-hint" "text-error"]]
      (is (not (str/includes? html cls))
          (str "form still emits " cls)))))

(deftest test-buttons-are-not-indigo
  (testing "ui/button.clj hardcoded bg-indigo-600 in an emerald-themed app"
    (let [html (str (chassis/html (button/button :text "Save"))
                    (chassis/html (button/link :text "Go" :href "/x")))]
      (doseq [cls ["indigo" "bg-blue" "text-white"]]
        (is (not (str/includes? html cls))
            (str "button still emits " cls)))
      (is (str/includes? html "spl-btn")))))

(deftest test-cmd-or-ctrl-enter-submits
  (testing "Save is a plain button on most of these forms, so Enter alone
            submits nothing, and a textarea needs a modifier regardless"
    (let [body (parse (form/form {:id "taxon-form"} [:input {:name "name"}]))
          form-el (.selectFirst body "form")]
      (is (= "$el.requestSubmit()"
             (.attr form-el "x-on:keydown.enter.cmd.prevent")))
      (is (= "$el.requestSubmit()"
             (.attr form-el "x-on:keydown.enter.ctrl.prevent"))
          "Alpine ANDs the modifiers on one listener, so ctrl needs its own"))))

(deftest test-a-form-can-override-the-submit-shortcut
  (let [body (parse (form/form {:x-on:keydown.enter.cmd.prevent "noop()"}
                               [:input {:name "name"}]))
        form-el (.selectFirst body "form")]
    (is (= "noop()" (.attr form-el "x-on:keydown.enter.cmd.prevent"))
        "caller attrs win over the defaults, as with every other attribute")))

(deftest test-a-region-swapped-form-disinherits-sync-and-target
  (let [body (parse (form/form (merge page/region-swap {:hx-post "/x"})
                               [:input {:name "name"}]))
        disinherit (set (str/split (.attr (.selectFirst body "form") "hx-disinherit")
                                   #" "))]
    (is (contains? disinherit "hx-sync")
        "a field's own request must not sync on the form and drop a Save")
    (is (every? disinherit ["hx-target" "hx-select"])
        "a field's own request must not swap the page region")))

(deftest test-add-buttons-wait-for-a-name
  (testing "an Add button beside a required name field stays disabled until
            the field holds a change, so it lights up when there is something
            to add"
    (with-redefs [z/url-for (constantly "/x")]
      (doseq [[what form-el] [["tag" (tag/add-form :action "/x" :all-tags [])]
                              ["synonym" (#'synonyms/add-form :taxon {:taxon/id 1})]]]
        (let [button (.selectFirst (parse form-el) "button[type=submit]")]
          (is (some? button) (str "the " what " form has a submit button"))
          (is (= "!dirty || !valid || submitting" (.attr button "x-bind:disabled"))
              (str "the " what " form's Add button is bound to the form state")))))))
