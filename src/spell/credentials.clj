(ns spell.credentials
  "Personal API-key helpers. Never accept commands from model or agent profiles."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.lang ProcessBuilder ProcessBuilder$Redirect]
           [java.util.concurrent FutureTask TimeUnit TimeoutException]))

(def ^:private endpoints
  {:anthropic "https://api.anthropic.com"
   :openai "https://api.openai.com/v1"
   :fireworks "https://api.fireworks.ai/inference/v1"})

(def ^:private helper-timeout-seconds 120)
(def ^:private max-output-bytes 4096)

(defn- fail [provider reason]
  (let [detail (case reason
                 :invalid-config "check the entry in ~/.spell/credentials.edn"
                 :timeout "timed out waiting for the keyring"
                 :exit "helper exited unsuccessfully; check the stored item and keyring access"
                 :invalid-output "expected a single nonempty API key"
                 :interrupted "lookup interrupted"
                 :execution "could not run the configured helper")]
    (throw (ex-info (str "Personal credential lookup for " (name provider) " failed: " detail)
                    {:provider provider :reason reason}))))

(defn- personal-file []
  (io/file (System/getProperty "user.home") ".spell" "credentials.edn"))

(defn- read-command [provider]
  (try
    (let [file (personal-file)]
      (when (.exists file)
        (with-open [r (java.io.PushbackReader. (io/reader file))]
          (let [config (edn/read {:eof nil} r)
                entry (get config provider)]
            (when-not (and (map? config) (= ::eof (edn/read {:eof ::eof} r)))
              (fail provider :invalid-config))
            (when (contains? config provider)
              (let [command (:api-key-command entry)]
                (when-not (and (map? entry) (= #{:api-key-command} (set (keys entry)))
                               (vector? command) (seq command)
                               (every? string? command)
                               (.isAbsolute (io/file (first command)))
                               (every? #(not (str/includes? % "\u0000")) command))
                  (fail provider :invalid-config))
                command))))))
    (catch Exception _ (fail provider :invalid-config))))

(defn- run-command [provider command]
  (try
    (let [process (-> (ProcessBuilder. ^java.util.List command)
                      (.directory (io/file (System/getProperty "user.home")))
                      (.redirectError ProcessBuilder$Redirect/DISCARD)
                      (.start))
          ;; A daemon reader bounds memory even for a noisy helper. Stderr is
          ;; discarded by the OS rather than accumulated or inherited.
          output (FutureTask. ^java.util.concurrent.Callable
                              (fn [] (.readNBytes (.getInputStream process) (inc max-output-bytes))))
          reader (doto (Thread. output "spell-credential-output")
                   (.setDaemon true))
          deadline (+ (System/nanoTime) (.toNanos TimeUnit/SECONDS helper-timeout-seconds))]
      (try
        (.close (.getOutputStream process))
        (.start reader)
        (let [bytes (.get output helper-timeout-seconds TimeUnit/SECONDS)
              text (String. ^bytes bytes java.nio.charset.StandardCharsets/UTF_8)]
          (when (> (alength ^bytes bytes) max-output-bytes)
            (fail provider :invalid-output))
          (when-not (.waitFor process (max 1 (- deadline (System/nanoTime))) TimeUnit/NANOSECONDS)
            (fail provider :timeout))
          (when-not (zero? (.exitValue process))
            (fail provider :exit))
          ;; Keys are printable ASCII, with at most one LF or CRLF terminator.
          ;; Do not trim: embedded/newline/whitespace output is a helper error.
          (when-not (re-matches #"[!-~]+(?:\r?\n)?" text)
            (fail provider :invalid-output))
          (str/replace text #"\r?\n$" ""))
        (finally
          (.destroyForcibly process)
          (.close (.getInputStream process))
          (.cancel output true))))
    ;; Do not attach the underlying exception: it may contain helper arguments.
    (catch clojure.lang.ExceptionInfo e (throw e))
    (catch TimeoutException _ (fail provider :timeout))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (fail provider :interrupted))
    (catch Exception _ (fail provider :execution))))

(defn resolve-api-key
  "Explicit key, then personal helper at the stock endpoint, then configured
   and default environment variables. Custom endpoints never read the file.
   A configured helper failure is terminal, not an environment fallback."
  [provider {:keys [api-key api-key-env base-url]}]
  (or api-key
      (when (= (get endpoints provider)
               (str/replace (or base-url (get endpoints provider)) #"/$" ""))
        (when-let [command (read-command provider)]
          (run-command provider command)))
      (when api-key-env (System/getenv api-key-env))
      (System/getenv (str (str/upper-case (name provider)) "_API_KEY"))))
