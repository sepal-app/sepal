(ns demo.photos-test
  (:require [clojure.test :refer [deftest is]]
            [demo.photos :as photos]))

(def ^:private fixture-photos
  [{:file "a.jpg" :size 100 :sha256 "unused" :media-type "image/jpeg"}
   {:file "b.jpg" :size 200 :sha256 "unused" :media-type "image/jpeg"}])

(defn- staged-sizes
  "`staged-sizes` over the fixture, with the bucket holding `objects`, a map of
  key to size."
  [objects]
  (photos/staged-sizes {:photos fixture-photos
                        :bucket "sepal-media"
                        :head-fn (fn [bucket key]
                                   (when (= "sepal-media" bucket)
                                     (some->> (get objects key) (hash-map :content-length))))}))

(deftest test-staged-photos-give-their-sizes
  (is (= {"a.jpg" 100 "b.jpg" 200}
         (staged-sizes {"_demo-media/a.jpg" 100 "_demo-media/b.jpg" 200}))))

(deftest test-a-missing-or-different-photo-is-refused
  ;; A different size is how an old copy left at the same key shows up.
  (let [e (try (staged-sizes {"_demo-media/a.jpg" 99})
               (catch clojure.lang.ExceptionInfo e e))]
    (is (= ["_demo-media/a.jpg is 99 bytes, not the 100 photos.edn records"
            "_demo-media/b.jpg is not in sepal-media"]
           (:problems (ex-data e)))
        "every problem is named, not only the first")))
