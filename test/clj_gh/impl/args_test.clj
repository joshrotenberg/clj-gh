(ns clj-gh.impl.args-test
  (:require [clj-gh.impl.args :as args]
            [clojure.string :as str]
            [clojure.test :refer [are deftest is]]))

(deftest query-string
  (are [params expected] (= expected (args/query-string params))
    {} ""
    {:state :open "per_page" 100 :a true} "a=true&per_page=100&state=open"
    {:q "is:open a&b=c ☃+"} "q=is%3Aopen+a%26b%3Dc+%E2%98%83%2B"))

(deftest mutation?
  (are [document expected] (= expected (args/mutation? document))
    "mutation { a }" true
    "mutation($x: I!) { a }" true
    "query A { b } mutation B { a }" true
    "fragment F on T { x } \n mutation{a}" true
    "# it's \"\nmutation { a }" true
    "query($s: String = \"}{\") { a } mutation { b }" true
    "query($s: String = \"\"\"a \" b\"\"\") { a } mutation { b }" true
    "\"unterminated\nmutation { a }" true
    "}} mutation { a }" true
    "{ mutation }" false
    "query($s: String = \"mutation { a }\") { a }" false
    "query($s: String = \"\\\" mutation\") { a }" false
    "{ a } # mutation { b }" false
    "query mutations { a }" false)
  (is (false? (args/mutation? (str "query($s: String = \""
                                   (str/join (repeat 100000 "a\\n")) "\") { a }")))))

(deftest paginated?
  (are [document expected] (= expected (args/paginated? document))
    "query($endCursor: String) {x(first: 1, after: $endCursor) {pageInfo {hasNextPage endCursor}}}" true
    "query($n: Int, $endCursor:String){x(after:$endCursor){nodes{a} pageInfo{endCursor hasNextPage}}}" true
    ;; Not usable for the first page, where the cursor is null.
    "query($endCursor: String!) {x(after: $endCursor) {pageInfo {hasNextPage endCursor}}}" false
    "query($endCursor: String) {x(first: 1) {pageInfo {hasNextPage endCursor}}}" false
    "query($endCursor: String) {x(after: $endCursor) {pageInfo {hasNextPage}}}" false
    "query($endCursor: String) {x(after: $endCursor) {pageInfo {endCursor} hasNextPage}}" false
    "query($endCursor: String) {x(after: $endCursor) {nodes {a}}} # pageInfo {hasNextPage endCursor}" false
    "query($endCursor: String) {x(after: $endCursor, q: \"pageInfo {hasNextPage endCursor}\") {a}}" false
    "query {x(after: \"$endCursor\") {pageInfo {hasNextPage endCursor}}} # $endCursor: String" false
    ;; gh follows the first pageInfo, so it must belong to the connection.
    "query($endCursor: String) {x(after: $endCursor, o: {f: A}) {totalCount nodes {labels(first: 1) {nodes {n}}} pageInfo {hasNextPage endCursor}}}" true
    "query($endCursor: String) {x(after: $endCursor) {nodes {labels(first: 1) {pageInfo {hasNextPage endCursor}}} pageInfo {hasNextPage endCursor}}}" false
    "query($endCursor: String) {y {pageInfo {hasNextPage endCursor}} x(after: $endCursor) {pageInfo {hasNextPage endCursor}}}" false
    "query($endCursor: String) {x(after: $endCursor) {nodes {a}} y {pageInfo {hasNextPage endCursor}}}" false
    "query($endCursor: String) {x(after: $endCursor) {p: pageInfo {hasNextPage endCursor}}}" false
    "query($endCursor: String) {x(after: $endCursor) {pageInfo: y {hasNextPage endCursor}}}" false))

(deftest graphql-pages
  (is (= ["api" "graphql" "--paginate" "--slurp" "--header=A: b" "--hostname=h"
          "--raw-field=query=q" "--raw-field=at=@/etc/passwd" "--field=b=true"
          "--field=n=3" "--raw-field=num=3" "--raw-field=s=OPEN" "--field=z=null"]
         (args/graphql-pages {:query "q" :headers {"A" "b"} :host "h"
                              :variables {:at "@/etc/passwd" :b true "n" 3 :num "3"
                                          :s :OPEN :z nil}}))))

(deftest api
  (are [opts expected] (= expected (args/api opts))
    {:path "user"} ["api" "--method=GET" "user"]
    {:path "a" :query {}} ["api" "--method=GET" "a"]
    {:path "a" :query {:b "-x"} :headers {"Accept" "t"} :host "h"}
    ["api" "--method=GET" "--header=Accept: t" "--hostname=h" "a?b=-x"]
    {:path "a" :method :patch :body nil} ["api" "--method=PATCH" "--input=-" "a"])
  (is (= ["api" "--method=DELETE" "a"] (args/api {:path "a" :method :delete}))))

(deftest issue-list
  (are [opts expected] (= (into ["issue" "list"] expected) (args/issue-list opts))
    {} []
    {:repo "a/b" :state :all :limit 5} ["--repo=a/b" "--state=all" "--limit=5"]
    {:labels ["help wanted" "a,b" "say \"hi\""]}
    ["--label=\"help wanted\"" "--label=\"a,b\"" "--label=\"say \"\"hi\"\"\""]
    {:assignee "@me" :author "-x" :mention "m" :milestone 3 :search "a --web"}
    ["--assignee=@me" "--author=-x" "--search=a --web" "--mention=m" "--milestone=3"]))

(deftest issue-view
  (is (= ["issue" "view" "7" "--repo=h.example/a/b"]
         (args/issue-view {:number 7 :repo "h.example/a/b"}))))
