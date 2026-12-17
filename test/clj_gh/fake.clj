(ns clj-gh.fake
  "A deterministic stand-in for the gh executable. It returns prepared
  responses in order and records each call. It never uses the network."
  (:require [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private script
  "#!/bin/sh
d=$(dirname \"$0\")
n=$(($(cat \"$d/count\") + 1))
echo $n > \"$d/count\"
: > \"$d/$n.args\"
[ $# -gt 0 ] && printf '%s\\0' \"$@\" > \"$d/$n.args\"
cat > \"$d/$n.in\"
env > \"$d/$n.env\"
if [ ! -f \"$d/$n.exit\" ]; then
  echo \"fake gh: no response prepared for call $n\" >&2
  exit 99
fi
cat \"$d/$n.out\"
cat \"$d/$n.err\" >&2
exit \"$(cat \"$d/$n.exit\")\"
")

(defn install!
  "Create a fake gh that answers successive calls with `responses`, maps of
  `:out`, `:err` and `:exit`. Return its directory."
  [responses]
  (let [dir (.getCanonicalPath
             (.toFile (Files/createTempDirectory "clj gh ☃ " (make-array FileAttribute 0))))]
    (spit (io/file dir "gh") script)
    (.setExecutable (io/file dir "gh") true)
    (spit (io/file dir "count") "0")
    (doseq [[n {:keys [out err exit]}] (map vector (rest (range)) responses)]
      (spit (io/file dir (str n ".out")) (or out ""))
      (spit (io/file dir (str n ".err")) (or err ""))
      (spit (io/file dir (str n ".exit")) (str (or exit 0))))
    dir))

(defn program [dir] (str dir "/gh"))

(defn calls
  "The recorded calls, each `{:args [...] :in \"...\" :env {...}}`."
  [dir]
  (for [n (range 1 (inc (parse-long (str/trim (slurp (io/file dir "count"))))))
        :let [read-file #(slurp (io/file dir (str n "." %)))
              args (read-file "args")]]
    {:args (if (= "" args) [] (vec (butlast (str/split args #"\u0000" -1))))
     :in (read-file "in")
     :env (into {} (keep #(let [[k v] (str/split % #"=" 2)] (when v [k v])))
                (str/split-lines (read-file "env")))}))

(defn delete! [dir]
  (run! io/delete-file (reverse (file-seq (io/file dir)))))

(defmacro with-gh
  "Bind `sym` to the directory of a fake gh with `responses`."
  [[sym responses] & body]
  `(let [~sym (install! ~responses)]
     (try ~@body (finally (delete! ~sym)))))
