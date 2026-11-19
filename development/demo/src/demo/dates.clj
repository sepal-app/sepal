(ns demo.dates
  "Moves a dataset's dates so its history ends just before the garden is built.

  The dataset is written against a fixed anchor day. A build shifts every date
  in it by the whole days from that anchor to the day before the build, so the
  newest event always reads as recent. Whole days keep every time of day as it
  was written, and a weekday moves by the same amount for every record.

  Records are the import format's JSON, read with string keys."
  (:require [sepal.app.cli.load-import :as load-import])
  (:import [java.time LocalDate]))

(def ^:private envelope
  "The record's own `created_at`, which every table may carry."
  #{["created_at"]})

(def date-fields
  "Table to the paths in its records that hold a date or a time.

  Propagation dates are not here: propagations are not an import file, and
  whatever creates them shifts its own."
  (merge (zipmap load-import/tables (repeat envelope))
         {"accession" (conj envelope
                            ["data" "date_received"]
                            ["data" "date_accessioned"])
          "collection" (conj envelope ["data" "collected_date"])
          "material_change" (conj envelope ["data" "changed_at"])
          "observation" (conj envelope
                              ["data" "observed_on"]
                              ["data" "next_check_on"])
          "activity" (conj envelope ["data" "created_at"])}))

(defn shift-time
  "`s` moved by `days`. `s` begins with a `YYYY-MM-DD` date, and whatever
  follows it -- a time of day, an offset -- is kept as written."
  [s days]
  (if-let [[_ date rest] (re-matches #"(\d{4}-\d{2}-\d{2})(.*)" s)]
    (str (.plusDays (LocalDate/parse date) days) rest)
    (throw (ex-info (format "Not a date or a time: %s" (pr-str s))
                    {:value s}))))

(defn shift-records
  "`records` from `table`'s file with every date in `date-fields` moved by
  `days`. A field that is absent or null stays that way."
  [table records days]
  (let [paths (get date-fields table)]
    (mapv (fn [record]
            (reduce (fn [record path]
                      (if (some? (get-in record path))
                        (update-in record path shift-time days)
                        record))
                    record paths))
          records)))
