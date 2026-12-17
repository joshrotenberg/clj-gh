(ns clj-gh.server
  "A local stand-in for GitHub. The real gh sends all its requests to a Unix
  socket, through the `http_unix_socket` setting in a temporary configuration.
  Nothing uses the network or the user's login."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io ByteArrayOutputStream InputStream]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels Channels ServerSocketChannel SocketChannel]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util Locale]))

(defn- read-line* [^InputStream in]
  (let [out (ByteArrayOutputStream.)]
    (loop []
      (let [b (.read in)]
        (cond
          (= -1 b) (when (pos? (.size out)) (str out))
          (= 10 b) (str/trimr (.toString out "UTF-8"))
          :else (do (.write out b) (recur)))))))

(defn- read-chunks [^InputStream in]
  (let [out (ByteArrayOutputStream.)]
    (loop []
      (let [size (Long/parseLong (read-line* in) 16)]
        (.write out (.readNBytes in size))
        (read-line* in)
        (if (pos? size) (recur) (.toByteArray out))))))

(defn- read-request [^InputStream in]
  (when-let [start (read-line* in)]
    (let [[method target] (str/split start #" ")
          headers (into {} (map #(let [[k v] (str/split % #": ?" 2)] [(.toLowerCase ^String k Locale/ROOT) v]))
                        (take-while seq (repeatedly #(read-line* in))))
          body (String. ^bytes (if (= "chunked" (get headers "transfer-encoding"))
                                 (read-chunks in)
                                 (.readNBytes in (parse-long (get headers "content-length" "0"))))
                        "UTF-8")]
      {:method (keyword (.toLowerCase ^String method Locale/ROOT))
       :host (get headers "host")
       :target target
       :body (if (str/starts-with? (get headers "content-type" "") "application/json")
               (json/parse-string body)
               body)})))

(defn- response-bytes [{:keys [status body] :or {status 200}}]
  (let [body (.getBytes ^String (json/generate-string body) "UTF-8")
        head (str "HTTP/1.1 " status " Status\r\nContent-Type: application/json; charset=utf-8\r\n"
                  "Content-Length: " (count body) "\r\nConnection: close\r\n\r\n")]
    [(.getBytes head "UTF-8") body]))

(defn- answer! [^SocketChannel channel handler requests]
  (with-open [channel channel]
    (when-let [request (read-request (Channels/newInputStream channel))]
      (swap! requests conj request)
      (let [response (handler request)]
        ;; Without a response the connection just ends.
        (when (not= :close response)
          (let [out (Channels/newOutputStream channel)]
            (run! #(.write out ^bytes %) (response-bytes response))
            (.flush out)))))))

(defn- in-thread
  "Run `f` in a daemon thread until it returns or a connection closes."
  [f]
  (doto (Thread. #(try (f) (catch java.io.IOException _)))
    (.setDaemon true)
    .start))

(defn start!
  "Answer requests with `handler`, a function from a request to
  `{:status :body}` or `:close`. Returns `:env` for gh, `:requests` and `:stop!`."
  [handler]
  ;; The path of a Unix socket must be short.
  (let [dir (.toFile (Files/createTempDirectory (.toPath (io/file "/tmp")) "gh"
                                                (make-array FileAttribute 0)))
        socket (io/file dir "s")
        server (doto (ServerSocketChannel/open StandardProtocolFamily/UNIX)
                 (.bind (UnixDomainSocketAddress/of (str socket))))
        requests (atom [])]
    (spit (io/file dir "config.yml")
          (str "version: \"1\"\ntelemetry: disabled\nhttp_unix_socket: " socket "\n"))
    ;; A thread for each connection, because gh opens some that it does not use.
    (in-thread #(while true
                  (let [channel (.accept server)]
                    (in-thread (fn [] (answer! channel handler requests))))))
    ;; gh keeps some answers in a cache on disk. It must not be the user's.
    {:env (into {"GH_CONFIG_DIR" (str dir) "GH_TOKEN" "dummy-token" "GH_HOST" "github.com"}
                (map #(vector % (str dir)))
                ["XDG_CACHE_HOME" "XDG_STATE_HOME" "XDG_DATA_HOME"])
     :requests requests
     :stop! #(do (.close server)
                 (run! io/delete-file (reverse (file-seq dir))))}))
