(ns sepal.app.tiles.fixture
  "Writes small PMTiles v3 archives for the reader's tests."
  (:require [sepal.app.tiles.pmtiles :as pmtiles])
  (:import [java.io ByteArrayOutputStream]
           [java.nio ByteBuffer ByteOrder]
           [java.util.zip GZIPOutputStream]))

(defn- varint [^ByteArrayOutputStream out n]
  (loop [n n]
    (if (< n 0x80)
      (.write out (int n))
      (do (.write out (int (bit-or 0x80 (bit-and n 0x7f))))
          (recur (unsigned-bit-shift-right n 7))))))

(defn- directory [entries]
  (let [out (ByteArrayOutputStream.)]
    (varint out (count entries))
    (reduce (fn [prev {:keys [tile-id]}] (varint out (- tile-id prev)) tile-id) 0 entries)
    (doseq [{:keys [run-length]} entries] (varint out run-length))
    (doseq [{:keys [length]} entries] (varint out length))
    ;; 0 means "straight after the previous entry", as real archives write it.
    (reduce (fn [prev {:keys [offset] :as e}]
              (varint out (if (and prev (= offset (+ (:offset prev) (:length prev)))) 0 (inc offset)))
              e)
            nil entries)
    (.toByteArray out)))

(defn- gzip [^bytes bs]
  (let [out (ByteArrayOutputStream.)]
    (with-open [gz (GZIPOutputStream. out)] (.write gz bs))
    (.toByteArray out)))

(defn archive
  "The bytes of an archive holding `tiles`, a map of [z x y] to bytes. With
  :leaf? the root points at one leaf directory holding every entry, and with
  :leaf-size at leaves of that many entries each. With :gzip? directories are
  gzipped, as Protomaps builds write them. :tile-compression is written to the
  header as given, 1 (none) by default."
  [tiles & {:keys [leaf? leaf-size gzip? tile-compression] :or {tile-compression 1}}]
  (let [sorted (sort-by key (update-keys tiles (fn [[z x y]] (pmtiles/tile-id z x y))))
        data (ByteArrayOutputStream.)
        entries (vec (for [[id ^bytes bs] sorted]
                       (let [offset (.size data)]
                         (.write data bs)
                         {:tile-id id :offset offset :length (alength bs) :run-length 1})))
        pack (if gzip? gzip identity)
        groups (when (or leaf? leaf-size) (partition-all (or leaf-size (count entries)) entries))
        leaves (mapv #(pack (directory %)) groups)
        leaf (when (seq leaves)
               (let [out (ByteArrayOutputStream.)]
                 (doseq [^bytes l leaves] (.write out l))
                 (.toByteArray out)))
        root (pack (if leaf
                     (directory (map (fn [group offset ^bytes l]
                                       {:tile-id (:tile-id (first group)) :offset offset
                                        :length (alength l) :run-length 0})
                                     groups
                                     (reductions + 0 (map #(alength ^bytes %) leaves))
                                     leaves))
                     (directory entries)))
        root-offset 127
        leaf-offset (+ root-offset (alength ^bytes root))
        data-offset (+ leaf-offset (if leaf (alength ^bytes leaf) 0))
        header (doto (ByteBuffer/allocate 127) (.order ByteOrder/LITTLE_ENDIAN))]
    (.put header (.getBytes "PMTiles" "US-ASCII"))
    (.put header (byte 3))
    (doseq [n [root-offset (alength ^bytes root) 0 0
               leaf-offset (if leaf (alength ^bytes leaf) 0)
               data-offset (.size data)
               (count entries) (count entries) (count entries)]]
      (.putLong header n))
    (.put header (byte 1))                    ; clustered
    (.put header (byte (if gzip? 2 1)))       ; internal compression
    (.put header (byte tile-compression))     ; tile compression
    (.put header (byte 1))                    ; tile type: mvt
    (let [out (ByteArrayOutputStream.)]
      (.write out (.array header))
      (.write out ^bytes root)
      (when leaf (.write out ^bytes leaf))
      (.write out (.toByteArray data))
      (.toByteArray out))))
