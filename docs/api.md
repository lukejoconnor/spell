# Spell API And Configuration

This document describes the public API and configuration surface for running Spell from another program.

A run supplies task input, chooses a model profile, chooses an agent profile, and may override model and agent defaults. Model profiles describe how Spell calls an LLM provider. Agent profiles describe the Spell runtime profile exposed to the model.

## Clojure Entry Point

```clojure
(require '[spell.api :as spell])

(spell/run {:prompt "Answer with the number 42."
            :model-profile "config/model-profiles/openai-tc.edn"
            :agent-profile "config/agent-profiles/cli.agent.edn"})
```

`spell.api/run` accepts one map and returns one map.

## Run Inputs

Exactly one of `:prompt` or `:init` is required.

| Option | Required | Description |
|---|---:|---|
| `:prompt` | one of `:prompt`, `:init` | Natural-language task. Spell wraps this in the standard completion program. |
| `:init` | one of `:prompt`, `:init` | Complete Spell program string. The program is evaluated directly. |
| `:model-profile` | yes | Model profile selection. Accepts a model profile path, an inline model profile map, or an already constructed low-level provider instance. |
| `:agent-profile` | yes | Agent profile selection. Accepts an `.agent.edn` path. |


## Run Overrides And Controls

These options are scoped to one invocation of `run`.

| Option | Default | Description |
|---|---:|---|
| `:model` | model profile `:default-model` | Model choice, overriding the model profile, for this run. |
| `:reasoning-effort` | model profile `:default-reasoning-effort` | Reasoning-effort override for this run. |
| `:budget` | agent profile `:default-budget` or runtime default | Maximum spend in dollars for the run. `nil` means the configured default. `0` means unlimited. |
| `:depth` | unlimited | Maximum recursive LLM depth for this run. |
| `:max-consecutive-errors` | agent profile value or 3 | Positive-integer lifecycle-local reader/evaluation failure limit. Overrides the root agent profile for this run; see [Error recovery](error-recovery.md). |
| `:coordinator` | `{:max-edges 10000}` | Per-run coordination capacity. `:max-edges` must be a positive integer and counts pending hyperedges, regardless of target count. Admission rejects atomically before sending requests or launching children. |
| `:context-max-chars` | 10000 | Maximum characters inserted by one tool-result or message contribution, including binding syntax. Integer of at least 128; `nil` uses the default. |
| `:trace-dir` | none | When non-nil, record a Spell execution trace in this directory. |
| `:dogfood` | false | Enable human feedback and automatic exact PATTERNS API install/edit journals at `.spell/feedback.edn` (or `SPELL_FEEDBACK_PATH`). Children share this run's mode/destination/identity; independent API runs get distinct identities. See [module ownership and journals](./installable-modules.md#automatic-dogfood-module-edit-journal) for scope and committed-edit recording failures. |
| `:usage-tracker` | fresh atom | Existing usage atom to accumulate token and cost accounting into. |
| `:user-reader` | none | When non-nil, register the interactive `:user` handle and read from this reader. The caller retains ownership of the reader. Spell requests cancellation of its reader task and clears input state when the run ends, so use a finite reader or one whose blocking read responds to thread interruption. An arbitrary reader that ignores interruption must be unblocked by its owner before reuse. |
| `:log-writer` | none | Writer for raw LLM debugging output. Pass `*out*` or another writer for logging. |


## Self-calls and Receipt

`(!llm-self prefix)` generates and evaluates a completion without implicitly receiving messages. `(!llm-self prefix {:receive? true})` accepts one mailbox batch after generation and before evaluation, so messages arriving during generation can replace the generated trailing action. The only option is boolean `:receive?`, defaulting to `false`; invalid options fail before a model call. Each nested self-call makes its own choice. Recovery preserves the originating call's receipt policy.

`!extend`, `!call-now`, `!print`, `!peek`, and both stages of `!compact` explicitly enable receipt. `(receive completion)` is an effect builtin that accepts one batch into a canonical completed quine and returns the transformed program as data. It neither evaluates the program nor calls a model. Invalid input is rejected before consumption; an empty mailbox returns the input unchanged. It is available even when the `agents` namespace is omitted, and requires an active agent outside computation futures.

Startup, receiving continuations, and explicit receipt establish the context used for later resumption. A raw helper's context is temporary, even if it is a quine. Returning from it preserves any newer context established by a receiving descendant. Explicit waits and dormant wakeups resume the latest such context and receive normally. Receipt atomically claims incoming requests; wait admission continues to consider every pending incoming obligation, including unread requests.

Receipt annotations are associated with the following message binding: `startup: tail not run`, `pre-eval: tail not run`, `wait resumed`, `dormant resumed`, and `receive: not evaluated`. A skipped tail refers only to that entry's trailing expression, not earlier effects. Explicit `receive` returns transformed code without evaluating it. Wait and dormant labels identify the resume pathway; they do not prove which prior effects ran. Use captured dispatches, received edges, and effect receipts for that evidence.

## Bounded result snapshots

Set `:context-max-chars` in `spell.api/run` to an integer at least 128 (default 10000); CLI `--context-max-chars CHARS` forwards it. This is a per-output reader-rendered UTF-16 target, not an aggregate packet cap or model token limit. Each output has 20% grace before shortening toward the target. Leading `{:max-chars N}` options on `!call-now`, `!peek`, and `!print`, and `(serialize value N)`, can override it upward or downward; nil uses the default and invalid/negative limits are rejected.

Effects compute full ordinary results before insertion. At tool-result and communication-body boundaries the next turn receives an ordinary snapshot with omission data where necessary. `!call-now` binds that snapshot, not a hidden full original. There is no automatic result storage or retrieval API. Later continuation rendering and `persist` preserve the retained snapshot without re-capping it. Exact request/lifecycle metadata remains outside bounded bodies.

Raw operational IO/web/MCP calls use `{:ok boolean :out payload :err text-or-nil}`, retaining process `:exit` and HTTP `:status`. Serialization adds `:truncated false` for a complete snapshot or `:truncated true` when it omits returned data, preserving an existing true flag and success/status metadata. Line ranges and character windows select the requested result and do not set this flag. Pure accessors and asynchronous/thunk control values have documented narrow exceptions. See [bounded results and explicit paging](bounded-results.md) for the complete call table, omission semantics, source coordinates, character ranges, explicit state and future retention. Invalid API configuration raises an exception; execution failures use the return shape below.

## Return Shape

On success:

```clojure
{:result value
 :usage-tracker usage-atom
 :trace-dir "/path/to/trace"} ; only when :trace-dir was supplied
```

On failure:

```clojure
{:error "message"
 :error-data {...}
 :usage-tracker usage-atom
 :trace-dir "/path/to/trace"} ; only when :trace-dir was supplied
```

The API catches evaluation and provider exceptions and returns them as data. Input validation errors throw.

At the end of a run, the API closes resources owned by the compiled agent. Embedders that call `spell.agent/compile-agent-spec` directly should call `spell.agent/close-compiled-agent!` when they are finished with the compiled function.

## Examples

Run a natural-language task:

```clojure
(spell/run {:prompt "Flip a fair coin and return :heads or :tails."
            :model-profile "config/model-profiles/openai-tc.edn"
            :agent-profile "config/agent-profiles/base-tc.agent.edn"})
```

Run a complete Spell program:

```clojure
(spell/run {:init "(do (+ 20 22))"
            :model-profile "config/model-profiles/openai-tc.edn"
            :agent-profile "config/agent-profiles/base-tc.agent.edn"})
```

Run with common overrides:

```clojure
(spell/run {:prompt "Solve the task, using tools if needed."
            :model-profile "config/model-profiles/openai-tc.edn"
            :agent-profile "config/agent-profiles/cli.agent.edn"
            :model "gpt-5.4"
            :reasoning-effort "medium"
            :budget 2.00
            :depth 20
            :trace-dir "traces/run-001"})
```

Log raw LLM output to stdout:

```clojure
(spell/run {:prompt "Return 42."
            :model-profile "config/model-profiles/openai-tc.edn"
            :agent-profile "config/agent-profiles/base-tc.agent.edn"
            :log-writer *out*})
```

Use an inline model profile map:

```clojure
(spell/run {:prompt "Return 42."
            :model-profile {:provider :openai
                            :default-model "gpt-5.4"
                            :force-tool-call true
                            :use-responses-api true}
            :agent-profile "config/agent-profiles/base-tc.agent.edn"})
```


## Model Profiles

Model profiles describe how to call an LLM service. They own endpoint, authentication, model-call policy, transport behavior, retry behavior, timeouts, pricing, and provider-specific request features.

Model profile files live under `config/model-profiles/` and use EDN maps.

```clojure
{:provider :openai
 :api-key-env "WORK_OPENAI_KEY"
 :default-model "gpt-6-astra"
 :default-reasoning-effort "medium"
 :use-responses-api true
 :force-tool-call true
 :max-tokens 32768
 :default-agent-profile "../agent-profiles/base-tc.agent.edn"}
```

### Model Profile Options

| Option | Applies to | Description |
|---|---|---|
| `:provider` | all | API provider implementation. Supported values are `:openai`, `:anthropic-pf`, `:anthropic-tc`, `:codex-tc`, `:fireworks`, `:fireworks-tc`, `:ollama`, and `:test`. |
| `:api-key-env` | `:openai`, `:anthropic-pf`, `:anthropic-tc`, `:fireworks`, `:fireworks-tc` | Select the account from this environment variable. If set in a profile, the named variable must contain a key. |
| `:base-url` | `:openai`, `:codex-tc`, `:fireworks`, `:fireworks-tc`, `:ollama` | API base URL. |
| `:default-model` | all model-backed providers | Default model. `spell.api/run :model` may override it for one run. |
| `:default-reasoning-effort` | `:openai`, `:codex-tc`, `:anthropic-pf`, `:anthropic-tc`, `:fireworks`, `:fireworks-tc` | Provider-neutral reasoning setting. `spell.api/run :reasoning-effort` may override it for one run. |
| `:max-tokens` | all hosted model providers | Maximum response tokens requested from the provider. |
| `:retries` | all hosted model providers | Retry schedule for transient provider failures, expressed as sleep durations in seconds. |
| `:request-timeout-sec` | `:openai`, `:codex-tc`, `:anthropic-pf`, `:anthropic-tc`, `:fireworks`, `:fireworks-tc` | Per-request timeout in seconds. Codex defaults to 300 seconds for the complete HTTP exchange, including the streamed response body; use a positive integer to override. Its plain-text calls inherit this deadline. Expiry raises a non-retryable HTTP timeout. |
| `:sse-idle-timeout-sec` | `:anthropic-pf`, `:anthropic-tc`, `:fireworks`, `:fireworks-tc` | Streaming timeout in seconds with no received bytes. |
| `:sse-completion-timeout-sec` | `:anthropic-pf`, `:anthropic-tc`, `:fireworks`, `:fireworks-tc` | Total streaming response timeout in seconds. |
| `:costs` | all | Pricing overrides merged into `data/pricing.edn`. |
| `:cache-read-ratio` | all | Cost-table helper used when deriving cache-read prices from base input prices. |
| `:default-agent-profile` | all | Agent profile selected by higher-level helpers when none is supplied. `spell.api/run` still requires `:agent-profile`. |
| `:use-responses-api` | `:openai` | Use the OpenAI Responses API instead of Chat Completions. |
| `:force-tool-call` | `:openai` | Require a `spell_suffix` custom tool call. |
| `:prompt-cache-key` | `:openai`, `:codex-tc` | Stable prompt cache key reused across model calls when cache-prefixing is enabled. |
| `:auth-file` | `:codex-tc` | Path to Codex/ChatGPT auth JSON. |
| `:account-id` | `:codex-tc` | ChatGPT account id header override. |
| `:chat-template` | `:fireworks` | Fireworks completions chat template keyword or explicit template map. |
| `:convert-think?` | `:fireworks` | Convert a leading `<think>...</think>` block into a Spell `think` form. |
| `:responses` | `:test` | Declarative response sequence for tests. |
| `:response-rules` | `:test` | Prompt-matching response rules for tests. |
| `:response` | `:test` | Single fixed test response. |
| `:prefill?` | `:test` | Whether the test provider reports prefill support. |

`:default-reasoning-effort` maps to each provider's native mechanism. The checked-in OpenAI and Codex profiles default to `medium`; `spell.api/run :reasoning-effort` may override them. Prefill behavior is derived from provider capability and the selected agent prompt profile.

### Current models and pricing

The no-model CLI/Codex and bundled OpenAI defaults remain **GPT-6 Astra**. Family selectors `gpt` / `astra` and `sol` now select **GPT-6.2 Astra / Sol**; `gpt6`, `gpt6astra`, `sol61`, and `gpt61sol` retain their older versions. `fable` and `haiku` select **Fable 5.2** and **Haiku 5.5**; `haiku45` retains the previous Haiku. Anthropic constructor/profile defaults and `opus` / `sonnet` remain Claude 5.5. No bundled profile defaults change. Explicit provider prefixes are preserved: for example, `anthropic-pf:opus55` selects Opus 5.5's plain-text path without assistant prefill.

Standard USD per million tokens. New December models use verified December 5, 2026 rates; older rows retain the October audit:

| Model | Aliases | Input | Cache read | Cache write | Output |
|---|---|---:|---:|---:|---:|
| GPT-6.2 Astra | `gpt`, `astra`, `astra62`, `gpt62`, `gpt62astra` | $8 | $0.40 | $10 | $40 |
| GPT-6.2 Sol | `sol`, `sol62`, `gpt62sol` | $2 | $0.10 | $2.50 | $10 |
| GPT-6 Astra | `gpt6`, `gpt6astra` | $10 | $1 | $12.50 | $50 |
| GPT-6.1 Sol | `sol61`, `gpt61sol` | $2 | $0.10 | $2.50 | $10 |
| GPT-6 Sol (comparator) | `sol6`, `gpt6sol` | $2 | $0.20 | $2.50 | $10 |
| GPT-6 Luna | `luna`, `luna6`, `gpt6luna` | $0.10 | $0.01 | $0.125 | $0.50 |
| Claude Opus 5.5 | `opus`, `opus55` | $4 | $0.20 | $5 | $20 |
| Claude Sonnet 5.5 | `sonnet`, `sonnet55` | $2 | $0.20 | $2.50 | $10 |
| Claude Fable 5.2 | `fable`, `fable52` | $8 | $0.20 | $10 | $40 |
| Claude Haiku 5.5 | `haiku`, `haiku55` | $0.10 | $0.01 | $0.125 | $0.50 |
| Kimi K3.1 Pro | `kimi`, `kimi31`, `kimik31`, `kimi31pro` | $2 | $0.20 | $2* | $10 |
| GLM 5.3 | `glm`, `glm53` | $1.40 | $0.26 | $1.40* | $4.40 |
| Qwen3.8 Max | `qwen`, `qwen38`, `qwen38max` | $2 | $0.25 | $2* | $6 |
| DeepSeek V4.1 Flash 1017 | `deepseek41flash` | $0.30 | $0.006 | $0.30* | $1.20 |
| Claude Fable 5.1 | `fable51` | $10 | $0.25 | $12.50 | $50 |

Sources: OpenAI [Astra 6.2](https://developers.openai.com/api/docs/models/gpt-6.2-astra), [Sol 6.2](https://developers.openai.com/api/docs/models/gpt-6.2-sol), [Astra](https://developers.openai.com/api/docs/models/gpt-6-astra), [Sol 6.1](https://developers.openai.com/api/docs/models/gpt-6.1-sol), [Sol 6](https://developers.openai.com/api/docs/models/gpt-6-sol), [Luna](https://developers.openai.com/api/docs/models/gpt-6-luna), and [Claude pricing](https://platform.claude.com/docs/en/about-claude/pricing). Anthropic cache-write rates here are for five-minute caching; extended cache duration and premium/regional service rates are not selected by these profiles. Published release/capability documentation does not guarantee access for any particular API key, account, Codex subscription, or region.

All listed GPT-6 models use Responses in Spell, including plain-text calls and per-call model overrides. Tool calling with reasoning requires Responses; the tool-call profile already forces this transport. Astra (6 and 6.2) and Sol (6.1 and 6.2) support `low`, `medium`, `high`, `xhigh`, and `max`, but not `none` or `minimal`. Sol 6 and Luna additionally support `none`, but not `minimal`. Unsupported efforts fail locally, without a silent remap. These models have a 1,050,000-token context and 128,000-token output ceiling; **Spell's configured output limits remain unchanged** (OpenAI 32,768; Codex 16,384).

For these GPT-6 models, a request with **more than 272,000 input tokens** is priced at **2x input/cache rates and 1.5x output rates for the entire request**, including reasoning output. Spell sums that request's uncached, cached, and cache-write input, then freezes its dollar cost before accumulation and budget checks. Exactly 272,000 stays at standard rates; several small requests do not trigger a tier merely because their aggregate input exceeds the threshold. Legacy aggregate-only usage records lack request boundaries and retain standard-tier fallback estimates. Cost overrides may specify `:long-context {:threshold 272000 :input-multiplier 2.0 :output-multiplier 1.5}` alongside normal map rates; replacing a model's entry without this metadata opts out of tier selection.

Opus 5.5 always uses adaptive thinking; Sonnet 5.5 defaults to adaptive thinking. Both reject forced tool choice and assistant prefill, so Spell sends `tool_choice: auto` with the existing `spell_suffix` tool and validates returned tool output. Neither builder emits `temperature`, `top_p`, or `top_k`; nondefault values are rejected by these models. `none` and `minimal` are not supported output efforts (also rejected for Fable 5.1). Use `low`, `medium`, `high`, `xhigh`, or `max`; numeric `--thinking` requests use adaptive thinking rather than manual budgets on these models. Explicit disabled/manual-thinking maps are rejected for Claude 5.5. Both Claude 5.5 models have 1M context and 128K output ceilings, but Spell keeps the existing 16,384-token profile limits. Thinking shares that output budget.

For Sonnet 5.5's lowest-thinking mode, set **explicit agent-profile** `:thinking {:type "between_tools"}` and optionally `:reasoning-effort "low"`, `"medium"`, or `"high"`. Omitted effort uses the model's default `high`. Only the `:type` field is allowed in this thinking map; `xhigh`/`max` and other model families are rejected. This is not an alias for effort `none`. Keep effort fixed within a provider conversation when using this mode; Spell does not introduce hidden conversation state. See [Sonnet migration](https://platform.claude.com/docs/en/models/sonnet-5-5/migration-guide) and [Opus migration](https://platform.claude.com/docs/en/models/opus-5-5/migration-guide).

Explicit older comparators remain: `sonnet5`, `sonnet46`, `opus48`, `opus46`, `opus45`, `fable5`, and `gpt56sol`. To retain previous generic Claude behavior, select `sonnet5` / `opus48` explicitly, or set that exact `:default-model` in a custom model profile. No model migration changes Spell's dynamic scope, explicit state, ordinary orchestration, or system prompts.

Kimi K3 is available through Fireworks with `bin/spell -m fireworks-tc:kimi-k3 -R high "task"`. The aliases `kimi3` and `kimik3` select the same provider model, `accounts/fireworks/models/kimi-k3`. Spell sends high effort through the [Fireworks Anthropic-compatible Messages API](https://docs.fireworks.ai/tools-sdks/anthropic-compatibility#reasoning-effort-mapping). Its [published serverless prices](https://fireworks.ai/models/fireworks/kimi-k3) are $3/M input tokens, $0.30/M cached input tokens, and $15/M output tokens; the shared pricing table uses ordinary input pricing for cache writes.

December additions: [GPT-6.2 Astra](https://developers.openai.com/api/docs/models/gpt-6.2-astra) and [Sol](https://developers.openai.com/api/docs/models/gpt-6.2-sol) use Responses (or the existing Codex transport), with 30-minute cache-write prices above and the same request-local 272,000-token tier described above.

[Fable 5.2](https://platform.claude.com/docs/en/models/fable-5-2/whats-new-fable-5-2) always uses adaptive thinking and automatic tool choice; manual/disabled thinking and assistant prefill are rejected. [Haiku 5.5](https://platform.claude.com/docs/en/models/haiku-5-5/migration-guide) rejects assistant prefill. Spell uses automatic tool choice so Haiku can think before calling the suffix tool. Explicitly disabling thinking forces the suffix tool. Both support efforts `low`, `medium`, `high`, `xhigh`, and `max`, not `none` or `minimal`. Haiku's default effort is medium; explicit disabled-thinking mode supports only `low`, `medium`, or `high`. Plain-text requests use one user message without assistant prefill. For Fable in the CLI, use the tool-call alias `fable` or pair `-m anthropic-pf:fable` with `-a config/agent-profiles/io-msg.agent.edn` for plain-text suffixes. Haiku requests with **more than 100,000 total input tokens** cost **5x all categories for the entire request**; exactly 100,000 stays at standard rates. Anthropic costs are frozen per request before usage accumulation, so separate small requests do not accidentally enter that tier.

The new Fireworks aliases use the existing Anthropic-compatible Messages tool-call transport, not raw completions. Exact IDs are `accounts/fireworks/models/kimi-k3p1-pro`, `accounts/fireworks/models/glm-5p3`, `accounts/fireworks/models/qwen3p8-max`, and `accounts/fireworks/models/deepseek-v4p1-flash-1017`; short IDs work with `fireworks-tc:`. See [Fireworks pricing](https://fireworks.ai/pricing) and its [model catalog](https://fireworks.ai/models). Chat/function-calling support is not evidence of raw-prefill reasoning support: these additions do not expand Spell's raw-completions reasoning allowlist. Enabled thinking on the Messages endpoint requires automatic rather than forced tool choice. *Fireworks cache writes use ordinary input pricing by convention, not a separately published write rate. Older `kimi27`, `kimi3`, `glm52`, `qwen37p`, and exact DeepSeek V4 Pro IDs remain unchanged. Account access and successful live generation are distinct from documented model support.

Low-level provider constructor functions may accept direct `:api-key` values for programmatic use. For the CLI and model profiles, configure a personal credential helper or use an API-key environment variable.

### Personal API-key helpers

CLI constructors and file/inline model profiles share credential resolution:

1. An explicit low-level constructor `:api-key` wins.
2. A profile that names `:api-key-env` selects that account. If the variable is missing or blank, Spell reports the missing credential and stops.
3. Otherwise, at the standard endpoint, Spell uses the personal helper when configured. The CLI and bundled profiles follow this path.
4. Without a helper for that endpoint, Spell uses the provider's default `ANTHROPIC_API_KEY`, `OPENAI_API_KEY` or `FIREWORKS_API_KEY`.

The optional file `~/.spell/credentials.edn` is keyed by provider family:

```edn
{:openai {:api-key-command ["/usr/bin/security" "find-generic-password"
                           "-s" "spell/openai" "-a" "api-key" "-w"]}
 :anthropic {:api-key-command ["/usr/bin/secret-tool" "lookup"
                              "service" "spell/anthropic" "account" "api-key"]}}
```

These illustrate macOS and Linux helpers respectively; choose the one available
on your machine. See [setup instructions](./start.md#api-keys-from-your-existing-secret-store)
for secure interactive storage on both platforms.

Use a regular, user-owned credentials file and an owner-controlled `~/.spell` directory. Both must exclude group and other write permission. Spell rejects a symlink at either location. Each entry contains exactly `:api-key-command`, a nonempty vector of strings
whose first element is an absolute executable path. Arguments are literal:
there is no shell interpolation or expansion. Commands are read exclusively
from the personal file; model and agent profiles cannot supply them.
Run a single foreground helper. A wrapper should use `exec` to replace itself with the secret-manager command. The helper has closed stdin, discarded stderr, a two-minute execution limit,
and bounded stdout (4096 bytes). Its result must be a nonempty printable ASCII
key with at most one final LF or CRLF. Failures expose neither command/output
nor underlying exception details and never silently fall back to environment
credentials. The returned key is not exported to child environments.

Personal helpers are restricted to the fixed Anthropic endpoint and the exact
OpenAI `https://api.openai.com/v1` and Fireworks
`https://api.fireworks.ai/inference/v1` base URLs (one trailing slash is accepted).
Custom endpoints do not read the personal file and retain explicit-key and
environment authentication. This prevents a project custom base URL from
redirecting a personal helper credential. Codex login-file authentication is
independent and unchanged. Helpers are invoked per provider construction;
Spell does not persist their output to disk.

## Agent Profiles

Agent profiles describe the Spell runtime profile exposed to the model. They own the system prompt, available Spell namespaces, sub-agent topology, output contract, and recovery behavior.

Agent profile files live under `config/agent-profiles/` and use EDN maps.

```clojure
{:base base-tc.agent.edn
 :agent-name cli
 :agent-description "CLI default: full capabilities for interactive use"
 :default-model-profile "../model-profiles/openai-tc.edn"
 :default-budget 1.00
 :available-agents {explore explore.agent.edn}
 :namespaces
 {io       stdlib/io
  web      stdlib/web
  patterns stdlib/patterns
  agents   stdlib/agents
  globals  stdlib/globals}}
```

### Agent Options

| Option | Description |
|---|---|
| `:base` | Parent `.agent.edn` file. Child scalar options override parent scalar options; `:namespaces` and `:mcp-servers` merge by key. |
| `:agent-name` | Human-readable agent name, usually a symbol. Defaults to the profile filename without `.agent.edn` or `.edn`. |
| `:agent-description` | Short description used by generated documentation and `workers/` descriptions. |
| `:system-prompt` | System prompt, either an inline string or `{:file "relative/path.txt"}`. |
| `:default-model-profile` | Default model profile. `spell.api/run :model-profile` may override it for one run. |
| `:default-budget` | Default maximum spend in dollars. `spell.api/run :budget` may override it for one run. |
| `:recover` | Recovery behavior used when evaluating model output fails. See [Error recovery](error-recovery.md). |
| `:max-consecutive-errors` | Positive integer, default 3. Inherited unless overridden. The Nth consecutive own reader/evaluation failure is terminal; successful completions and accepted handoffs reset. See [Error recovery](error-recovery.md). |
| `:format` | Structured output contract used to validate and repair model output. |
| `:format-retries` | Maximum format-repair attempts when `:format` is configured. |
| `:available-agents` | Explicit sub-agent set exposed through the `workers/` namespace. Omit it to inherit the base profile's workers; use `[]` to disable them. |
| `:namespaces` | Spell namespaces exposed to the agent. |
| `:mcp-servers` | Stateless MCP servers and per-capability permissions. Child profiles merge this map by server alias. See [MCP Server Profiles](#mcp-server-profiles). |

### Namespace Values

The `:namespaces` map accepts several reference forms:

| Form | Meaning |
|---|---|
| `stdlib/io` | Built-in stdlib namespace. |
| `stdlib/io/read-file` | Nested item from a stdlib namespace. |
| `[stdlib/io stdlib/patterns]` | Merge multiple namespace maps. |
| `some_file.clj/some-var` | Load a Clojure file and resolve a public var. |
| `{:file "path/to/file"}` | Read file content as a string. |
| `{:file "path/to/file.clj" :items {name var}}` | Load selected vars from a Clojure file into a namespace map. |

### Sub-Agent Values

The `:available-agents` option accepts:

| Form | Meaning |
|---|---|
| omitted | Inherit the base profile's workers if inherited; otherwise expose no `workers/` namespace. |
| `[]` | Disable `workers/`, overriding any base profile workers. |
| vector of symbols | Expose only the listed `.agent.edn` files from the profile directory. |
| map | Explicit mapping from `workers/` names to agent profile files or inline mini agent profile specs. |

Inline mini specs can use agent profile options such as `:agent-description`, `:system-prompt`, `:default-model-profile`, `:format`, and `:namespaces`.

Start configured workers through `agents/spawn` or `agents/spawn-ask`, for example
`(agents/spawn-ask workers/explore "Inspect the relevant files.")`. Directly calling
a compiled worker from an active agent or its computation future is rejected,
because it would create an untracked lifecycle wait. Nested `!llm-self` remains
the supported same-agent model call.

Sub-agent resolution happens when the parent agent is compiled. Each `:available-agents` entry is resolved to an agent profile spec and compiled into a runnable function exposed in the `workers/` namespace. If the sub-agent profile spec has its own `:default-model-profile`, that profile is used. Otherwise the sub-agent inherits the parent agent's resolved model profile. Model differences should usually be represented by choosing a different `:default-model-profile`; otherwise the sub-agent uses the inherited profile's `:default-model`.

## Agent Skills

Agent Skills package reusable instructions in a directory containing `SKILL.md`. Every compiled Spell agent receives a prompt-only `skills` namespace that progressively discloses these files. Catalog injection is always on for compiled agents — including workers and other explicitly compiled sub-agents — for compatibility; there is no profile option to disable it.

### Discover skills

Spell snapshots three scopes when it compiles an agent:

| Scope | Location |
|---|---|
| Bundled | `resources/skills/` shipped with Spell |
| Repository | `.agents/skills` in the working directory and each parent through the Git worktree root |
| User | `$HOME/.agents/skills` |

Skill directories may be symlinks. Malformed or unreadable skills are skipped with bounded diagnostics instead of aborting compilation. Skills added after compilation are available to the next compiled agent.

### Write and use a skill

The directory name must match the skill's Agent Skills-compatible `name`; `description` tells the model when the skill applies. See the [Agent Skills specification](https://agentskills.io/) for the standard format:

```markdown
---
name: review-results
description: Review analysis results and report material statistical or presentation issues.
---

Inspect the analysis inputs and outputs, then report prioritized findings with supporting evidence.
```

The initial prompt contains only each skill's name, description, and `SKILL.md` path, within an 8000-character catalog. An explicit `$review-results` request or a matching task description tells the agent to load the complete instructions before acting:

```clojure
'(!describe skills :review-results)
```

Duplicate names are resolved at discovery time: the nearest repository-local root wins over more distant repository roots, repository-local wins over the user root, and the user root wins over bundled skills. Only the winning skill appears in the catalog and in `!describe` detail. On-demand `SKILL.md` disclosure is capped at 65536 characters, with a visible `... [truncated, N chars total]` notice appended when the cap applies. Spell bundles canonical `coding` and `context-efficiency` workflow skills.

### Supporting files and permissions

A skill may refer to adjacent `references/`, `scripts/`, and `assets/` paths. Spell reports the skill directory as their relative base. Loading a skill adds instructions only: supporting files still require an existing capability such as `io`, and skill metadata does not grant tools, namespaces, or permissions.

## MCP Server Profiles

Spell consumes stateless MCP servers as ordinary effect namespaces. It implements exactly MCP `2026-07-28`; it does not initialize a session, negotiate an older protocol, or send `Mcp-Session-Id`.

### Configure a server

Reusable server profiles live under `config/mcp-servers/` by convention. A Streamable HTTP profile contains the connection and secret references, never a bearer token:

```clojure
{:transport {:http {:url "https://example.com/mcp"}}
 :auth {:bearer-token-env "EXAMPLE_MCP_TOKEN"}
 :headers {"X-Workspace" {:env "EXAMPLE_WORKSPACE"}}
 :timeout-sec 120
 :max-response-bytes 16777216}
```

A stdio profile uses an argument vector, not a shell command:

```clojure
{:transport {:stdio {:command ["my-mcp-server" "--stdio"]
                     :env {"SERVICE_TOKEN" {:env "EXAMPLE_MCP_TOKEN"}}
                     :max-message-bytes 16777216
                     :stderr-max-line-bytes 65536
                     :stderr-max-lines 200}}
 :timeout-ms 120000}
```

Stdio children receive only a minimal launch environment (`PATH`, home/temp/locale, and Java location when present) plus the explicit `:env` map. Declare every service credential or setting the server needs. Values sourced through `{:env ...}` are redacted if the server echoes them in content or diagnostics.

An agent profile grants access and chooses the server alias:

```clojure
{:mcp-servers
 {research
  {:server "../mcp-servers/example.mcp.edn"
   :tools {search "searchRepositories"
           issue  "getIssue"}
   :resources true
   :prompts ["review"]
   :completion true
   :subscriptions true}}}
```

`:tools :all` grants every currently and subsequently discovered tool. A map both allowlists and renames tools; a collection allowlists without renaming. Resources and prompts accept `true`, `:all`, or a collection of URIs/names. Agent-profile permissions are authoritative; server annotations are descriptive only.

The example above generates a `research/` namespace containing the two permitted tools and the shared `mcp/` namespace for resources, prompts, completion, catalog refresh, server information, and subscriptions.

Subscriptions use the protocol filter shape, for example `(mcp/listen-send :research {"toolsListChanged" true "resourceSubscriptions" ["repo://README.md"]} :observer)`. The acknowledgement is protocol bookkeeping; subsequent granted notifications are sent to the handle.

### Explore from the CLI

The human-operated CLI mirrors the compact `mcp-explorer` workflow:

```bash
bin/spell mcp list config/mcp-servers/example.mcp.edn
bin/spell mcp inspect config/mcp-servers/example.mcp.edn searchRepositories
bin/spell mcp call config/mcp-servers/example.mcp.edn searchRepositories -a query 'language:clojure'
bin/spell mcp info config/mcp-servers/example.mcp.edn
bin/spell mcp doctor config/mcp-servers/example.mcp.edn
bin/spell mcp scaffold https://example.com/mcp
```

Use `--json` for structured output, `--raw` for a complete tool result, and `-N` for expanded catalog text. `call` accepts an argument JSON object or `-` for stdin; repeatable `-a NAME VALUE` pairs override it. A configured alias can be explored with `--agent-profile PATH`. A one-shot stdio server is a JSON command array such as `'["my-server","--stdio"]'`.

For a complete runnable configuration backed by the official Python SDK, see the [MCP Everything example](https://github.com/lukejoconnor/spell/blob/main/examples/mcp-everything.md).

### Supported surface

Spell supports `server/discover`, tools, resources and resource templates, prompts, completion, request-scoped subscriptions, Streamable HTTP, and stdio. It preserves structured, text, multimodal, embedded-resource, link, metadata, and semantic-error results internally while bounding the model-facing view.

MRTR/elicitation and Tasks are intentionally unsupported together. Deprecated Roots, Sampling, and Logging are not implemented. OAuth authorization and MCP Apps are separate future modules; the current authentication surface is environment-backed bearer and custom headers. Normal Spell use requires no JavaScript, Python, or external MCP SDK.

The optional `clojure -M:test-mcp-interop` development check uses the official Python SDK pinned at `mcp==2.0.0`. It is separate from normal dependencies and tests. The implementation's exact wire fixtures cover the current stateless contract; `test/interop/README.md` records why no stable conformance-runner result is claimed yet.

## Config Defaults And Run Overrides

These profile defaults can be overridden for one run:

| Concept | Config field | API override |
|---|---|---|
| Model profile selected by an agent profile | agent profile `:default-model-profile` | `run :model-profile` |
| Agent profile selected by model profile helpers | model profile `:default-agent-profile` | `run :agent-profile` |
| Model | model profile `:default-model` | `run :model` |
| Reasoning effort | model profile `:default-reasoning-effort` | `run :reasoning-effort` |
| Budget | agent profile `:default-budget` | `run :budget` |

## Multi-Agent Coordination

The optional `agents/` namespace exposes immediate `ask` and `spawn-ask` operations
that return collection IDs, waiting wrappers `!ask` and `!spawn-ask`, and the shared
`!wait`/`!sleep` primitive. It also exposes `cancel`, `status`, `graph`, `out-edges`,
and `in-edges` for retained collections. See [multi-agent coordination](multi-agent.md)
for signatures, lifecycle results, cancellation, and the non-deadlock guarantee.
Future orchestration uses `blocking/request` for an atomic request/result token
and `blocking/send-await` to request and collect directly; both create tracked
agent dependencies.

## In-run mailing-list pattern

The `patterns` namespace exposes exactly `install`, `catalog`, `source`, `update`, and `call` for [installable modules](./installable-modules.md). Source discovery selects worktree-root (cwd outside git) `.spell/modules`, then HOME `.spell/modules`, then bundles; catalog reports selected `:origin`. Loading is inert. Definitions live under run-local globals `:modules`, separate from application state. Explicitly save ordinary `patterns/source` data to keep code across fresh runs; reinstall does not reload or reset ownership/journals. Every participant can install/reuse `:mailing-list`; exactly one administrator initializes board state with `(patterns/call :mailing-list :init options)`. Ordinary operations call direct entries, `(patterns/call :mailing-list operation args)`. Init defaults to `[:general]`, or accepts explicit `:lists`; initializers and list creators are subscribed atomically. Configured `agents/spawn-ask` with an explicit startup program replaces board-specialized spawning. Enable `patterns`, `globals`, and `agents`. Quiet posts, paginated digests with explicit acknowledgements and retention gaps, urgent notification, and tracked onboarding are described in [In-run mailing lists](./mailing-list.md). The bundled `mailing-list` skill gives compact examples. State is isolated per `spell.api/run`, not durable across JVM exits.
