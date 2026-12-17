(ns clj-gh.impl.resource
  "Normalizes the JSON of gh's `--json` flag. A table per resource maps each
  public field to gh's name for it and a function for its value."
  (:require [clj-gh.impl.parse :as parse]
            [clojure.string :as str]))

(defn- text
  "A string, or nil for gh's empty string in place of a missing value."
  [s]
  (when-not (str/blank? s) s))

(defn- enum
  "\"NOT_PLANNED\" to :not-planned."
  [s]
  (some-> (text s) str/lower-case (str/replace "_" "-") keyword))

(defn- user [{:strs [login name is_bot] :as m}]
  (when (text login)
    (cond-> {:login login}
      (contains? m "name") (assoc :name (text name))
      (contains? m "is_bot") (assoc :bot? (boolean is_bot)))))

(defn- label [{:strs [name description color]}]
  {:name name :description (text description) :color color})

(defn- milestone [m]
  (when m
    (let [{:strs [number title description dueOn]} m]
      {:number number :title title :description (text description) :due-on dueOn})))

(defn- comment* [{:strs [id url author authorAssociation body createdAt]}]
  {:id id
   :url url
   :author (user author)
   :author-association (enum authorAssociation)
   :body body
   :created-at createdAt})

(defn- each [f] #(mapv f %))

(def issue-fields
  {:assignees ["assignees" (each user)]
   :author ["author" user]
   :body ["body" identity]
   :closed-at ["closedAt" identity]
   :comments ["comments" (each comment*)]
   :created-at ["createdAt" identity]
   :id ["id" identity]
   :labels ["labels" (each label)]
   :milestone ["milestone" milestone]
   :number ["number" identity]
   :pinned? ["isPinned" boolean]
   :state ["state" enum]
   :state-reason ["stateReason" enum]
   :title ["title" identity]
   :updated-at ["updatedAt" identity]
   :url ["url" identity]})

(defn json-flag
  "The `--json` flag that requests `fields`."
  [table fields]
  (str "--json=" (str/join "," (map #(first (table %)) (distinct fields)))))

(defn- normalize
  "Convert one JSON object to a map with exactly `fields`, or nil when gh left one
  out."
  [table fields object]
  (when (and (map? object)
             (every? #(contains? object (first (table %))) fields))
    (into {}
          (map (fn [field]
                 (let [[json-name convert] (table field)]
                   [field (convert (get object json-name))])))
          fields)))

(defn parse-one [table fields out]
  (normalize table fields (:value (parse/json out))))

(defn parse-many [table fields out]
  (let [objects (:value (parse/json out))]
    (when (vector? objects)
      (let [items (mapv #(normalize table fields %) objects)]
        (when (every? some? items) items)))))
