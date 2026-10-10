(ns sepal.app.routes.tiles-test
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [peridot.core :as peri]
            [sepal.app.routes.tiles.tile :as tile]
            [sepal.app.test :as app.test]
            [sepal.app.test.fixtures :as tf]
            [sepal.app.test.system :refer [*app* *db* default-system-fixture]]
            [sepal.app.tiles :as tiles]
            [sepal.app.tiles.fixture :as fixture]
            [sepal.user.interface :as user.i]
            [zodiac.core :as z]))

(use-fixtures :once default-system-fixture)

(deftest test-not-in-proxy-mode
  (tf/testing "the test system has no proxy, so the route answers 404"
    {[::user.i/factory :key/user] {:db *db* :password "testpassword123" :role :reader}}
    (fn [{:keys [user]}]
      (let [sess (app.test/login (:user/email user) "testpassword123")]
        (is (= 404 (:status (:response (peri/request sess "/tiles/0/0/0")))))))))

(deftest test-needs-a-login
  (let [{:keys [response]} (peri/request (peri/session *app*) "/tiles/0/0/0")]
    (is (= 303 (:status response)))
    (is (= "/login" (get-in response [:headers "Location"])))))

(deftest test-handler
  (fs/with-temp-dir [dir {}]
    (let [archive-path (fs/path dir "planet.pmtiles")
          _ (fs/write-bytes archive-path (fixture/archive {[0 0 0] (.getBytes "zero")}))
          source (tiles/proxy-source {:upstream (str archive-path) :cache-dir (str (fs/path dir "cache"))})
          request (fn [z x y] (tile/handler {::z/context {:tile-source source}
                                             :path-params {:z z :x x :y y}}))]
      (testing "a held tile is served with its type"
        (let [{:keys [status headers body]} (request "0" "0" "0")]
          (is (= 200 status))
          (is (= "application/vnd.mapbox-vector-tile" (get headers "Content-Type")))
          (is (nil? (get headers "Content-Encoding")) "the fixture's tiles are not compressed")
          (is (= "zero" (String. ^bytes body)))))
      (testing "a tile the archive does not hold is empty"
        (is (= 204 (:status (request "1" "0" "0")))))
      (testing "coordinates outside the zoom are not found"
        (is (= 404 (:status (request "1" "2" "0"))))
        (is (= 404 (:status (request "x" "0" "0"))))))))
