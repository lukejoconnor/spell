(ns spell.credentials
  "Personal API-key helpers. Never accept commands from model or agent profiles."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io ByteArrayOutputStream InputStream]
           [java.lang ProcessBuilder ProcessBuilder$Redirect ProcessHandle]
           [java.nio.file Files LinkOption Path]
           [java.nio.file.attribute PosixFileAttributes PosixFilePermission]
           [java.util.concurrent TimeUnit]))

(def ^:private provider-defaults
  {:anthropic {:endpoint "https://api.anthropic.com" :env "ANTHROPIC_API_KEY"}
   :openai {:endpoint "https://api.openai.com/v1" :env "OPENAI_API_KEY"}
   :fireworks {:endpoint "https://api.fireworks.ai/inference/v1" :env "FIREWORKS_API_KEY"}})

(def ^:private helper-timeout-seconds 120)
(def ^:private max-output-bytes 4096)

(defn- fail [provider reason]
  (let [detail (case reason
                 :invalid-config "check the entry in ~/.spell/credentials.edn"
                 :unsafe-file "use an owner-controlled .spell directory and regular credentials.edn file, both without symlinks or group/other write access"
                 :timeout "timed out waiting for the keyring"
                 :exit "helper exited unsuccessfully; check the stored item and keyring access"
                 :invalid-output "expected a single nonempty API key"
                 :interrupted "lookup interrupted"
                 :execution "could not run the configured helper")]
    (throw (ex-info (str "Personal credential lookup for " (name provider) " failed: " detail)
                    {:provider provider :reason reason}))))

(defn- personal-file []
  (io/file (System/getProperty "user.home") ".spell" "credentials.edn"))

(def ^:private no-follow (into-array LinkOption [LinkOption/NOFOLLOW_LINKS]))

(defn- trusted-path? [^Path path directory?]
  (let [attrs (Files/readAttributes path PosixFileAttributes no-follow)
        owner (.. path getFileSystem getUserPrincipalLookupService
                  (lookupPrincipalByName (System/getProperty "user.name")))
        perms (.permissions attrs)]
    (and (= owner (.owner attrs))
         (if directory? (.isDirectory attrs) (.isRegularFile attrs))
         (not (contains? perms PosixFilePermission/GROUP_WRITE))
         (not (contains? perms PosixFilePermission/OTHERS_WRITE)))))

(defn- read-command [provider]
  (try
    (let [file (personal-file)
          path (.toPath file)]
      (when-not (Files/notExists path no-follow)
        (when-not (and (trusted-path? (.getParent path) true) (trusted-path? path false))
          (fail provider :unsafe-file))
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
    (catch clojure.lang.ExceptionInfo e (throw e))
    (catch Exception _ (fail provider :invalid-config))))

(defn- drain-output! [provider ^InputStream stream ^ByteArrayOutputStream output]
  ;; Read only currently available bytes. A helper that accidentally passes a
  ;; pipe to a background process cannot hold the caller waiting for EOF.
  (loop []
    (let [available (.available stream)]
      (when (pos? available)
        (when (> (+ (.size output) available) max-output-bytes)
          (fail provider :invalid-output))
        (let [bytes (.readNBytes stream available)]
          (.write output bytes 0 (alength bytes)))
        (recur)))))

(defn- run-command [provider command]
  (try
    (let [process (-> (ProcessBuilder. ^java.util.List command)
                      (.directory (io/file (System/getProperty "user.home")))
                      (.redirectError ProcessBuilder$Redirect/DISCARD)
                      (.start))
          deadline (+ (System/nanoTime) (.toNanos TimeUnit/SECONDS helper-timeout-seconds))]
      (try
        (.close (.getOutputStream process))
        (with-open [stream (.getInputStream process)]
          (let [output (ByteArrayOutputStream.)]
            (loop []
              (drain-output! provider stream output)
              (when-not (.waitFor process 50 TimeUnit/MILLISECONDS)
                (when (>= (System/nanoTime) deadline)
                  (fail provider :timeout))
                (recur)))
            (when-not (zero? (.exitValue process))
              (fail provider :exit))
            (drain-output! provider stream output)
            (let [text (.toString output "UTF-8")]
              (when-not (re-matches #"[!-~]+(?:\r?\n)?" text)
                (fail provider :invalid-output))
              (str/replace text #"\r?\n$" ""))))
        (finally
          (when (.isAlive process)
            (with-open [children (.descendants process)]
              (doseq [^ProcessHandle child (iterator-seq (.iterator children))]
                (.destroyForcibly child)))
            (.destroyForcibly process)))))
    ;; Helper output and exception causes may contain credentials.
    (catch clojure.lang.ExceptionInfo e (throw e))
    (catch InterruptedException _
      (.interrupt (Thread/currentThread))
      (fail provider :interrupted))
    (catch Exception _ (fail provider :execution))))

(defn resolve-api-key
  "An explicit constructor key or profile environment variable selects the account.
   Otherwise use a personal helper at the stock endpoint, then the default variable."
  [provider {:keys [api-key api-key-env base-url]}]
  (let [{:keys [endpoint env]} (get provider-defaults provider)]
    (cond
      api-key api-key
      api-key-env
      (let [value (System/getenv api-key-env)]
        (when (str/blank? value)
          (throw (ex-info (str "Set the API-key environment variable named by the "
                               (name provider) " profile: " api-key-env)
                          {:provider provider :env api-key-env})))
        value)
      :else
      (or (when (= endpoint (str/replace (or base-url endpoint) #"/$" ""))
            (when-let [command (read-command provider)]
              (run-command provider command)))
          (System/getenv env)))))
