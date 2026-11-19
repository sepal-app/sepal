(ns demo.photos-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is]]
            [demo.photos :as photos])
  (:import [java.awt.image BufferedImage]
           [java.io ByteArrayOutputStream]
           [java.security MessageDigest]
           [javax.imageio ImageIO]))

(defn- fixture-jpeg
  "The fixture's photo: an 8 by 8 green square, made here so that no image is
  committed."
  []
  (let [image (BufferedImage. 8 8 BufferedImage/TYPE_INT_RGB)
        out (ByteArrayOutputStream.)]
    (doseq [x (range 8) y (range 8)]
      (.setRGB image x y 0x4a7a3c))
    (ImageIO/write image "jpg" out)
    (.toByteArray out)))

(defn- sha256 [^bytes bs]
  (apply str (map #(format "%02x" %)
                  (.digest (MessageDigest/getInstance "SHA-256") bs))))

(def ^:private fixture-photos
  "Its entry, with the checksum taken from the bytes this JDK writes rather
  than recorded, so a change in the JPEG writer cannot break the tests."
  [{:file "fixture.jpg"
    :source "https://example.org/fixture.jpg"
    :sha256 (sha256 (fixture-jpeg))
    :media-type "image/jpeg"}])

(deftest test-stage-uploads-once
  (fs/with-temp-dir [cache {:prefix "demo-photos"}]
    (let [fetches (atom 0)
          puts (atom [])
          stage! (fn [exists?]
                   (photos/stage! {:photos fixture-photos
                                   :cache-dir (str cache)
                                   :bucket "sepal-media"
                                   :fetch-fn (fn [_] (swap! fetches inc) (fixture-jpeg))
                                   :head-fn (constantly exists?)
                                   :put-fn (fn [b k _] (swap! puts conj [b k]))}))]
      (is (= {"fixture.jpg" (alength ^bytes (fixture-jpeg))} (stage! false)))
      (is (= [["sepal-media" "_demo-media/fixture.jpg"]] @puts))
      (stage! true)
      (is (= 1 (count @puts)))
      (is (= 1 @fetches) "the second run reads the cached file"))))

(deftest test-stage-refuses-a-checksum-mismatch
  (fs/with-temp-dir [cache {:prefix "demo-photos"}]
    (let [puts (atom [])]
      (is (thrown? clojure.lang.ExceptionInfo
                   (photos/stage! {:photos fixture-photos
                                   :cache-dir (str cache)
                                   :bucket "sepal-media"
                                   :fetch-fn (fn [_] (.getBytes "not the photo"))
                                   :head-fn (constantly false)
                                   :put-fn (fn [b k _] (swap! puts conj [b k]))})))
      (is (empty? @puts))
      (is (not (fs/exists? (fs/path cache "fixture.jpg")))))))
