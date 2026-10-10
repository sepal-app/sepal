(ns sepal.app.tiles.pmtiles
  "A reader for PMTiles v3 archives: a header, directories of varint-encoded
  entries, and tile data, all read by byte range."
  (:import [java.io ByteArrayInputStream]
           [java.nio ByteBuffer ByteOrder]
           [java.util Arrays]
           [java.util.zip GZIPInputStream]))

(def ^:private initial-length
  "The header and root directory, which the spec keeps in the first 16 KiB."
  16384)

(defn tile-id
  "The tile's position on the archive's Hilbert curve: every tile of the
  lower zooms, then the tile's index on its own zoom's curve."
  [z x y]
  (loop [s (quot (bit-shift-left 1 z) 2) x x y y d 0]
    (if (< s 1)
      (+ (quot (dec (bit-shift-left 1 (* 2 z))) 3) d)
      (let [rx (if (pos? (bit-and x s)) 1 0)
            ry (if (pos? (bit-and y s)) 1 0)
            [x y] (if (zero? ry)
                    (let [[x y] (if (= 1 rx) [(- s 1 x) (- s 1 y)] [x y])] [y x])
                    [x y])]
        (recur (quot s 2) x y (+ d (* s s (bit-xor (* 3 rx) ry))))))))

(defn- parse-header [^bytes bs]
  (let [b (doto (ByteBuffer/wrap bs) (.order ByteOrder/LITTLE_ENDIAN))]
    (when-not (and (<= 127 (alength bs))
                   (= "PMTiles" (String. bs 0 7 "US-ASCII"))
                   (= 3 (.get b 7)))
      (throw (ex-info "Not a PMTiles v3 archive" {:reason :not-pmtiles})))
    {:root-offset (.getLong b 8)
     :root-length (.getLong b 16)
     :leaf-offset (.getLong b 40)
     :tile-data-offset (.getLong b 56)
     :internal-compression (.get b 97)
     :tile-compression (.get b 98)
     :tile-type (.get b 99)}))

(def ^:private max-leaves
  "How many leaf directories a reader keeps. A planet archive has many
  thousands; the map only revisits the few around where it is looking."
  64)

(defn- remember-leaf
  "`leaves` with `d` at `at`, emptied first when full."
  [leaves at d]
  (assoc (if (<= max-leaves (count leaves)) {} leaves) at d))

(defn- decompress [^bytes bs compression]
  (case (int compression)
    1 bs
    2 (with-open [in (GZIPInputStream. (ByteArrayInputStream. bs))] (.readAllBytes in))
    (throw (ex-info "Unsupported PMTiles directory compression"
                    {:reason :unsupported-compression :compression compression}))))

(defn- read-varint [^ByteArrayInputStream in]
  (loop [shift 0 n 0]
    (let [b (.read in)]
      (when (neg? b) (throw (ex-info "Truncated PMTiles directory" {:reason :truncated})))
      (let [n (bit-or n (bit-shift-left (bit-and b 0x7f) shift))]
        (if (zero? (bit-and b 0x80)) n (recur (+ shift 7) n))))))

(defn- parse-directory [^bytes bs]
  (let [in (ByteArrayInputStream. bs)
        n (read-varint in)
        column #(vec (repeatedly n (fn [] (read-varint in))))
        ids (vec (reductions + (column)))
        run-lengths (column)
        lengths (column)
        offsets (column)]
    (reduce (fn [entries i]
              (let [raw (offsets i)
                    offset (if (and (pos? i) (zero? raw))
                             (let [prev (entries (dec i))] (+ (:offset prev) (:length prev)))
                             (dec raw))]
                (conj entries {:tile-id (ids i) :run-length (run-lengths i)
                               :length (lengths i) :offset offset})))
            [] (range n))))

(defn- find-entry
  "The entry covering `id`: an exact match, or the run or leaf before it."
  [entries id]
  (loop [lo 0 hi (dec (count entries))]
    (if (<= lo hi)
      (let [mid (quot (+ lo hi) 2)
            cmp (compare id (:tile-id (entries mid)))]
        (cond (pos? cmp) (recur (inc mid) hi)
              (neg? cmp) (recur lo (dec mid))
              :else (entries mid)))
      (when (<= 0 hi)
        (let [e (entries hi)]
          (when (or (zero? (:run-length e)) (< (- id (:tile-id e)) (:run-length e)))
            e))))))

(defn open
  "A reader over `read-range`, a function of offset and length returning bytes."
  [read-range]
  (let [head (read-range 0 initial-length)
        {:keys [root-offset root-length internal-compression] :as header} (parse-header head)
        root (parse-directory (decompress (Arrays/copyOfRange ^bytes head (int root-offset)
                                                              (int (+ root-offset root-length)))
                                          internal-compression))]
    {:header header :root root :read-range read-range :leaves (atom {})}))

(defn tile-bytes
  "The tile's bytes as stored, compressed as the header's :tile-compression
  says, or nil when the archive does not hold it."
  [{:keys [header root read-range leaves]} z x y]
  (let [id (tile-id z x y)
        {:keys [tile-data-offset leaf-offset internal-compression]} header]
    (loop [entries root depth 0]
      (when-let [{:keys [offset length run-length]} (find-entry entries id)]
        (if (pos? run-length)
          (read-range (+ tile-data-offset offset) length)
          ;; The spec allows three levels of leaves.
          (when (< depth 3)
            (let [at (+ leaf-offset offset)
                  leaf (or (get @leaves at)
                           (let [d (parse-directory (decompress (read-range at length) internal-compression))]
                             (swap! leaves remember-leaf at d)
                             d))]
              (recur leaf (inc depth)))))))))
