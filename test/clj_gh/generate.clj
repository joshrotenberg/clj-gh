(ns clj-gh.generate
  "Generators of options from the schemas. Malli's own generators need another
  library for regular expressions. Here strings come from a fixed list, which has
  values that are hard to pass to a command."
  (:require [clojure.test.check.generators :as gen]
            [malli.core :as m]))

(def paginated-query
  "The only kind of query that `graphql-pages` runs."
  "query($endCursor: String) {x(after: $endCursor) {pageInfo {hasNextPage endCursor}}}")

(def strings
  ["main" "a/b" "h.example/a/b" "feat/x" "refs/heads/x" "a:b" "HEAD~1" "v1.0" "user.name"
   "a b" " -x" "-x" "--evil" "--evil=1" "+x" ":x" "a,b" "\"q\"" "'q'" "$(x)" "`x`" "a;b" "*"
   "@me" "@file" "{owner}" "." "..", "a..b" "a\nb" "\n" "\t" "" " " "☃" "é́" "\u0000"
   "https://me:pw@h.example/x" "ffffff" "2026-12-31T12:00:00Z"
   "0123456789abcdef0123456789abcdef01234567"])

(defn- matching [schema]
  (let [valid? (m/validator schema)
        found (filterv valid? strings)]
    (assert (seq found) (str "No string for " (pr-str schema)))
    (if (valid? paginated-query)
      ;; Often enough that a test with 100 cases always has it.
      (gen/frequency [[1 (gen/return paginated-query)] [4 (gen/elements found)]])
      (gen/elements found))))

(defn value
  "A generator of values for the subset of schemas that options use."
  [schema]
  (let [[type & more] (if (vector? schema) schema [schema])
        properties (when (map? (first more)) (first more))
        children (if properties (rest more) more)]
    (case type
      (:re :string) (matching schema)
      :and (matching schema)
      :any (gen/elements [nil 1 "x" {"k" [true "--evil"]}])
      :boolean gen/boolean
      :keyword (gen/elements [:a :a-b :n/k])
      :int (gen/choose (:min properties 0) (:max properties 1000))
      := (gen/return (first children))
      :enum (gen/elements children)
      :maybe (gen/one-of [(gen/return nil) (value (first children))])
      :or (gen/one-of (map value children))
      :vector (gen/vector (value (first children)) (:min properties 0) 3)
      :set (gen/set (value (first children)) {:max-elements 2})
      :map-of (gen/map (value (first children)) (value (second children)) {:max-elements 2})
      :map (gen/let [entries
                     (apply gen/tuple
                            (for [[k & entry] children
                                  :let [optional? (and (map? (first entry))
                                                       (:optional (first entry)))
                                        pair (gen/fmap #(vector k %) (value (last entry)))]]
                              (if optional?
                                (gen/one-of [(gen/return nil) pair])
                                pair)))]
             (into {} entries)))))
