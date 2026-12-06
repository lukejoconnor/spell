(ns spell.credentials-test
  (:import [java.lang ProcessHandle])
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [spell.credentials :as credentials]
            [spell.provider :as provider]
            [spell.cli :as cli]))

(defn- with-personal [config f]
  (let [dir (.toFile (java.nio.file.Files/createTempDirectory
                      (.toPath (io/file ".")) "credential-test-"
                      (make-array java.nio.file.attribute.FileAttribute 0)))
        file (io/file dir "credentials.edn")]
    (try
      (when config (spit file (pr-str config)))
      (with-redefs-fn {#'credentials/personal-file (constantly file)} f)
      (finally (doseq [file (reverse (file-seq dir))] (.delete file))))))

(defn- config [command]
  (zipmap [:anthropic :openai :fireworks]
          (repeat {:api-key-command command})))

(deftest helper-entrypoints
  (with-personal (config ["/usr/bin/printf" "synthetic-key\n"])
    (fn []
      (doseq [constructor [provider/anthropic-pf-provider provider/anthropic-tc-provider
                           provider/openai-provider provider/fireworks-provider
                           provider/fireworks-tc-provider]]
        (is (= "synthetic-key" (:api-key (constructor {}))))
        (is (= "explicit" (:api-key (constructor {:api-key "explicit"})))))
      (doseq [type [:anthropic-pf :anthropic-tc :openai :fireworks :fireworks-tc]]
        (is (= "synthetic-key"
               (:api-key (#'provider/load-provider-from-map
                           {:type type
                            :api-key-command ["/no/project/helper"]})))))
      (doseq [model ["anthropic-pf:claude-sonnet-5-5" "anthropic-tc:claude-sonnet-5-5"
                     "openai-tc:gpt-6-astra" "fireworks:glm-5" "fireworks-tc:kimi-k2p7-code"]]
        (is (= "synthetic-key" (:api-key (#'cli/make-provider {:model model})))))
      (let [file (java.io.File/createTempFile "profile-" ".edn" (io/file "."))]
        (try
          (spit file (pr-str {:provider :openai :api-key-env "PATH"}))
          (is (= (System/getenv "PATH") (:api-key (provider/load-provider (.getPath file)))))
          (finally (.delete file)))))))

(deftest endpoint-and-environment-boundary
  (with-personal (config ["/nonexistent/helper"])
    (fn []
      (doseq [url ["https://example.invalid/v1" "http://api.openai.com/v1"
                   "https://api.openai.com.evil/v1" "https://api.openai.com/v1?x=1"
                   "https://api.openai.com/v1/extra"]]
        (is (= (System/getenv "PATH")
               (credentials/resolve-api-key :openai {:base-url url :api-key-env "PATH"}))))
      (is (= "explicit" (credentials/resolve-api-key :openai {:api-key "explicit"})))
      (is (= (System/getenv "PATH") (credentials/resolve-api-key :openai {:api-key-env "PATH"})))
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"profile: SPELL_TEST_ABSENT_WORK_KEY"
                            (credentials/resolve-api-key :openai {:api-key-env "SPELL_TEST_ABSENT_WORK_KEY"})))
      (is (thrown? Exception (credentials/resolve-api-key :openai {}))))))

(deftest bounded-single-line-output
  (doseq [[output accepted?] [["synthetic" true] ["synthetic\n" true]
                              ["synthetic\r\n" true] ["" false] [" " false]
                              ["first\nsecond" false] ["key\n\n" false]
                              ["key\r" false] ["key\t" false]
                              [(apply str (repeat 4097 "x")) false]]]
    (with-personal (config ["/usr/bin/printf" "%s" output])
      (fn []
        (if accepted?
          (is (= "synthetic" (credentials/resolve-api-key :openai {})))
          (let [e (try (credentials/resolve-api-key :openai {})
                       (catch Exception e e))]
            (is (instance? clojure.lang.ExceptionInfo e))
            (is (nil? (ex-cause e)))
            (is (= {:provider :openai :reason :invalid-output} (ex-data e)))))))))

(deftest malformed-personal-config
  (doseq [command [nil [] ["relative"] "command" ["/bin/echo" 1]]]
    (with-personal (config command)
      #(is (thrown? Exception (credentials/resolve-api-key :openai {}))))))

(deftest absent-helper-environment
  (with-personal nil
    #(is (= (System/getenv "PATH")
            (credentials/resolve-api-key :openai {:api-key-env "PATH"})))))

(deftest helper-failure-redaction
  (doseq [command [["/bin/sh" "-c" "printf synthetic-secret >&2; exit 7"]
                   ["/missing/synthetic-secret"]
                   ["/bin/sh" "-c" "printf 'one\\ntwo\\n'"]]]
    (with-personal (config command)
      (fn []
        (let [e (try (credentials/resolve-api-key :openai {})
                     (catch Exception e e))]
          (is (instance? clojure.lang.ExceptionInfo e))
          (is (nil? (ex-cause e)))
          (is (not (str/includes? (str e (ex-data e)) "synthetic-secret"))))))))

(deftest personal-file-permissions
  (with-personal (config ["/usr/bin/printf" "synthetic"])
    (fn []
      (let [path (.toPath (#'credentials/personal-file))
            parent (.getParent path)
            permissions #(java.nio.file.attribute.PosixFilePermissions/fromString %)
            lookup-reason #(try (credentials/resolve-api-key :openai {})
                                (catch clojure.lang.ExceptionInfo e (:reason (ex-data e))))]
        (java.nio.file.Files/setPosixFilePermissions path (permissions "rw-rw-r--"))
        (is (= :unsafe-file (lookup-reason)))
        (java.nio.file.Files/setPosixFilePermissions path (permissions "rw-------"))
        (try
          (java.nio.file.Files/setPosixFilePermissions parent (permissions "rwxrwx---"))
          (is (= :unsafe-file (lookup-reason)))
          (finally (java.nio.file.Files/setPosixFilePermissions parent (permissions "rwx------"))))
        (let [target (.resolveSibling path "target.edn")]
          (java.nio.file.Files/move path target (make-array java.nio.file.CopyOption 0))
          (java.nio.file.Files/createSymbolicLink path (.getFileName target)
                                                  (make-array java.nio.file.attribute.FileAttribute 0))
          (is (= :unsafe-file (lookup-reason))))))))

(deftest foreground-helper-timeout
  (with-personal (config ["/bin/sleep" "10"])
    (fn []
      (with-redefs-fn {#'credentials/helper-timeout-seconds 0}
        #(is (= :timeout (try (credentials/resolve-api-key :openai {})
                              (catch clojure.lang.ExceptionInfo e (:reason (ex-data e))))))))))

(deftest locale-independent-environment-names
  (with-personal nil
    (fn []
      (let [java (io/file (System/getProperty "java.home") "bin" "java")
            home (.getParent (#'credentials/personal-file))
            expression "(require '[spell.credentials :as c]) (System/exit (if (every? #(= (name %) (c/resolve-api-key % {})) [:anthropic :openai :fireworks]) 0 1))"
            builder (ProcessBuilder.
                     [(str java) "-Duser.language=tr" "-Duser.country=TR"
                      (str "-Duser.home=" home) "-cp" (System/getProperty "java.class.path")
                      "clojure.main" "-e" expression])]
        (doseq [[env value] {"ANTHROPIC_API_KEY" "anthropic" "OPENAI_API_KEY" "openai"
                             "FIREWORKS_API_KEY" "fireworks"}]
          (.put (.environment builder) env value))
        (is (zero? (.waitFor (.start builder))))))))

(deftest foreground-helper-cleans-up-child
  (with-personal nil
    (fn []
      (let [file (#'credentials/personal-file)
            pid-file (io/file (.getParentFile file) "child-pid")
            command ["/bin/sh" "-c" "sleep 30 & echo $! > \"$1\"; wait" "test" (.getAbsolutePath pid-file)]]
        (spit file (pr-str (config command)))
        (with-redefs-fn {#'credentials/helper-timeout-seconds 1}
          #(is (= :timeout (try (credentials/resolve-api-key :openai {})
                                (catch clojure.lang.ExceptionInfo e (:reason (ex-data e)))))))
        (let [pid (Long/parseLong (str/trim (slurp pid-file)))]
          (when-let [child (.orElse (ProcessHandle/of pid) nil)]
            (try
              (.get (.onExit ^ProcessHandle child) 2 java.util.concurrent.TimeUnit/SECONDS)
              (finally (when (.isAlive ^ProcessHandle child) (.destroyForcibly ^ProcessHandle child)))))
          (is (not (.isPresent (ProcessHandle/of pid)))))))))
