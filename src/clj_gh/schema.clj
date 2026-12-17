(ns clj-gh.schema
  "Contracts for the public API, written as Malli schemas in plain data.

  This namespace does not depend on Malli. Every var holds EDN, so a consumer
  can read the schemas, serialize them, or pass them to Malli. The library
  checks option maps against the same data with a small built-in checker.")

;; Common options

(def Cwd
  "A directory. gh runs here."
  [:string {:min 1}])

(def Env
  "Variables added to the inherited environment."
  [:map-of :string :string])

(def Program
  "Name or path of the gh executable."
  [:string {:min 1}])

(def TimeoutMs
  "Milliseconds before the process is stopped."
  [:int {:min 1}])

(def common-entries
  "Map entries that every operation accepts."
  [[:cwd {:optional true} Cwd]
   [:env {:optional true} Env]
   [:program {:optional true} Program]
   [:timeout-ms {:optional true} TimeoutMs]])

(defn options
  "An options schema: the common entries and then `entries`. Closed, so a
  misspelled key is an error."
  [& entries]
  (-> [:map {:closed true}]
      (into common-entries)
      (into entries)))

(def Host
  "A GitHub host name, such as \"github.com\"."
  [:re "^[A-Za-z0-9][A-Za-z0-9.:-]*$"])

;; exec

(def ExecOptions
  (options
   [:args [:vector :string]]
   [:in {:optional true} :string]
   [:check? {:optional true} :boolean]))

(def ExecResult
  [:map
   [:args [:vector :string]]
   [:exit :int]
   [:out :string]
   [:err :string]])

;; Authentication

(def AuthStatusOptions
  (options
   [:host {:optional true} Host]))

(def Account
  [:map
   [:host :string]
   [:login [:maybe :string]]
   [:active? :boolean]
   [:state :keyword]
   [:error [:maybe :string]]
   [:scopes [:maybe [:vector :string]]]
   [:git-protocol [:maybe :keyword]]
   [:token-source [:maybe :string]]])

(def AuthStatus
  [:map
   [:accounts [:vector Account]]])

;; Errors

(def ErrorKind
  [:enum
   :invalid-options
   :invalid-cwd
   :program-not-found
   :timeout
   :parse-failed
   :unauthenticated
   :forbidden
   :rate-limited
   :not-found
   :no-repository
   :invalid-request
   :conflict
   :unavailable
   :command-failed])

(def ErrorData
  "The `ex-data` of every exception the library throws. Process keys are
  present when gh ran."
  [:map
   [:type [:= :clj-gh/error]]
   [:kind ErrorKind]
   [:op :keyword]
   [:message :string]
   [:problems {:optional true} [:vector :map]]
   [:http-status {:optional true} :int]
   [:cwd {:optional true} :string]
   [:args {:optional true} [:vector :string]]
   [:exit {:optional true} :int]
   [:out {:optional true} :string]
   [:err {:optional true} :string]
   [:timeout-ms {:optional true} :int]])
