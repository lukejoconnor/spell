(ns spell.credentials-test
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
                           {:type type :api-key-env "PATH"
                            :api-key-command ["/no/project/helper"]})))))
      (doseq [model ["anthropic-pf:claude-sonnet-5-5" "anthropic-tc:claude-sonnet-5-5"
                     "openai-tc:gpt-6-astra" "fireworks:glm-5" "fireworks-tc:kimi-k2p7-code"]]
        (is (= "synthetic-key" (:api-key (#'cli/make-provider {:model model})))))
      (let [file (java.io.File/createTempFile "profile-" ".edn" (io/file "."))]
        (try
          (spit file (pr-str {:provider :openai :api-key-env "PATH"}))
          (is (= "synthetic-key" (:api-key (provider/load-provider (.getPath file)))))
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
      (is (thrown? Exception (credentials/resolve-api-key :openai {:api-key-env "PATH"}))))))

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
        (let [e (try (credentials/resolve-api-key :openai {:api-key-env "PATH"})
                     (catch Exception e e))]
          (is (instance? clojure.lang.ExceptionInfo e))
          (is (nil? (ex-cause e)))
          (is (not (str/includes? (str e (ex-data e)) "synthetic-secret"))))))))
