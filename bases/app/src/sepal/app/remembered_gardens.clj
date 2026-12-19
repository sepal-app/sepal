(ns sepal.app.remembered-gardens
  "The cookie that lets sepal.app's Login page list the gardens this browser has
  signed in to.

  Set by the login route on the parent domain the instance is given, so the
  marketing site — a different host on the same domain — can read it. It holds
  hostnames, which are public, and no identity: a stolen copy names some gardens
  and opens none of them.

  Not HttpOnly, on purpose: the reader is JavaScript on a static page."
  (:require [clojure.data.json :as json]
            [clojure.string :as str]))

(def cookie-name "sepal_gardens")

(def ^:private max-entries 10)

(def ^:private one-year-seconds (* 365 24 60 60))

(defn- parse
  "The hostnames in an existing cookie value, or [] for anything that is not the
  flat JSON array of hostnames this namespace writes. A damaged cookie starts
  over rather than failing a login.

  Checked by splitting rather than with a JSON parser. Any page on the parent
  domain can write this cookie, and a parser's recursion overflows on a few
  thousand open brackets, which would fail every login in that browser."
  [value]
  (let [inner (when (re-matches #"\[.*\]" value)
                (subs value 1 (dec (count value))))
        ;; -1 keeps trailing empty strings, so "[\"a\",]" is refused.
        entries (when-not (str/blank? inner) (str/split inner #"," -1))]
    (if (and inner (every? #(re-matches #"\"[a-z0-9.-]+\"" %) entries))
      (mapv #(subs % 1 (dec (count %))) entries)
      [])))

(defn remember
  "The list with hostname first, no duplicates, at most max-entries."
  [existing-value hostname]
  (->> (parse (or existing-value ""))
       (remove #{hostname})
       (cons hostname)
       (take max-entries)
       vec))

(defn cookie
  "The ring cookie map for a response. :existing is the value the request
  carried, or nil."
  [{:keys [domain existing hostname]}]
  {:value (json/write-str (remember existing hostname))
   :domain domain
   :path "/"
   :max-age one-year-seconds
   :secure true
   :same-site :lax
   :http-only false})
