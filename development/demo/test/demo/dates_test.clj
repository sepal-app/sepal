(ns demo.dates-test
  (:require [babashka.fs :as fs]
            [clojure.data.json :as json]
            [clojure.test :refer [deftest is testing]]
            [demo.dates :as dates]))

(deftest test-shift-time-keeps-the-format
  (is (= "2026-11-22 09:33:25" (dates/shift-time "2026-11-01 09:33:25" 21)))
  (is (= "2026-11-22" (dates/shift-time "2026-11-01" 21))))

(deftest test-shift-records-moves-every-declared-field
  (is (= "2024-05-24"
         (get-in (first (dates/shift-records "observation"
                                             [{"data" {"observed_on" "2024-05-03"}}] 21))
                 ["data" "observed_on"]))))

(def ^:private import-dirs
  "Every dataset the build reads. The real one does not exist until it is
  written, so it is walked only when it does."
  ["development/demo/test-fixture/import"
   "development/demo/data/import"])

(defn- dated-strings
  "Every string under `x` that begins with a date, as `[path value]`."
  [x path]
  (cond
    (map? x) (mapcat (fn [[k v]] (dated-strings v (conj path k))) x)
    (sequential? x) (mapcat (fn [i v] (dated-strings v (conj path i))) (range) x)
    (and (string? x) (re-find #"^\d{4}-\d{2}-\d{2}" x)) [[path x]]
    :else []))

(deftest test-every-date-in-the-dataset-is-shifted
  ;; A date at a path date-fields does not name would keep its original value
  ;; while everything around it moved, so the history would contradict itself.
  (let [files (for [dir import-dirs
                    :when (fs/directory? dir)
                    file (fs/glob dir "*.json")]
                file)]
    (testing "the fixture is walked, so this cannot pass on no files"
      (is (seq files)))
    (doseq [file files
            :let [table (fs/strip-ext (fs/file-name file))
                  declared (get dates/date-fields table #{})]
            [i record] (map-indexed vector (json/read-str (slurp (fs/file file))))
            [path value] (dated-strings record [])]
      (is (contains? declared path)
          (format "%s record %d: %s holds %s, which date-fields does not shift"
                  file i (pr-str path) value)))))
