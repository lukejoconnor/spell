# Spell

Self-programmed execution (SPE) is when a language model (LM) acts as a self-orchestrating agent by writing a program which the harness simply evaluates. Spell (self-programmed execution language for LMs) is a language designed for SPE. SPE and Spell are described in [this paper](https://arxiv.org/abs/2605.06898). The language is based upon and embedded within Clojure. It is currently a prototype intended for academic research.

**[Documentation](https://lukejoconnor.github.io/spell/)** · [API and configuration](https://lukejoconnor.github.io/spell/api) · [Changelog](https://lukejoconnor.github.io/spell/CHANGELOG)

If you use Spell in your research, please cite:

> Luke J. O'Connor. [Self-Programmed Execution for Language-Model Agents](https://neurips.cc/virtual/2026/poster/155631). NeurIPS 2026.

## Contents

- [Core semantics](#core-semantics)
- [Quick start](#quick-start)
- [Spell language overview](#spell-language-overview)
  - [Relationship with Clojure](#relationship-with-clojure)
  - [The completion is the program](#the-completion-is-the-program)
  - [String literals](#string-literals)
  - [Quines and self-reference](#quines-and-self-reference)
  - [Effect boundary and `eval`](#effect-boundary-and-eval)
  - [The Spell wrapper](#the-spell-wrapper)
  - [Edit markers](#edit-markers)
  - [Error recovery](#error-recovery)
  - [Namespaces](#namespaces)
  - [Communication model](#communication-model)
- [Contributing](#contributing)
- [License](#license)

## Core semantics

In SPE, the same data, a model completion, is both the content of the model's context window and the program specifying what context is passed to a subsequent turn. Typically, this prefix is constructed by editing or appending the source code of the Spell program itself. For this reason, Spell is a Lisp dialect. It supports programmatic self-reference via a `quine` form: the expression `(quine name inner-expr)` binds to `name` the entire expression, not just `inner-expr`, as data, and then evaluates `inner-expr`. It also features *edit markers*, which direct an `apply-edits` function to excize or replace certain expressions inside a `quote` or `quine` form.

A Spell program is often re-evaluated as the prefix of a newly generated program, and this is problematic if it has side effects (in particular, LM self-calls). To address this, Spell programs are pure except for expressions which are explicitly evaluated by `eval`, and they have a special structure, called the Spell wrapper:

```clojure
(quine completion          ; 1. bind the current completion as data
  (eval                    ; 4. evaluate the trailing expression
    (do
      ...                  ; 2. ordinary local computation
      '(effectful-expression)))) ; 3. return quoted trailing expression
```

The inner `do` block returns the value of its last expression, the trailing expression, which is normally a quoted expression with effects. This expression is evaluated by the outer `eval`. On a subsequent turn, if an expression is appended after the trailing expression, it becomes inert data.

## Quick start

Clone the repo and follow [Install and run](docs/start.md), or ask your agent to use the repo-local `spell-setup` skill. Spell needs Java and the Clojure CLI. The default GPT-6 Astra model uses your Codex sign-in. For a direct OpenAI, Anthropic, or Fireworks API run, the guide covers one-time keyring setup and environment variables.

The most convenient way to run Spell is via the CLI:

```bash
# Run a bundled example
bin/spell -v -e hello-world

# Chat with the agent
bin/spell -e chat

# Ask the default agent to do something
bin/spell "Inspect the examples directory and suggest one example to run next."

# See options
bin/spell -h
```

To run `spell` directly instead of `bin/spell`, put this checkout's `bin/` directory on your `PATH`.

The no-model default remains GPT-6 Astra through Codex. Select `-m astra` / `-m sol` for GPT-6.2 Astra / Sol through OpenAI, or prefix either alias with `codex-tc:`. `-m fable` / `-m haiku` select Fable 5.2 / Haiku 5.5; `-m kimi`, `-m glm`, and `-m qwen` select Kimi K3.1 Pro, GLM 5.3, and Qwen3.8 Max through Fireworks. Luna 6, Opus 5.5, Sonnet 5.5, exact older IDs, and versioned comparators remain available (including `haiku45` for previous Haiku). These require the corresponding provider credentials and account access. See the [model and pricing reference](https://lukejoconnor.github.io/spell/api#current-models-and-pricing) for version aliases, reasoning controls, and request-local long-context pricing.

### Examples

- [Hello world](examples/hello-world.md) makes one minimal model self-call and composes its result.
- [Coin flip](examples/coin-flip.md) uses recursive self-calls with a programmatic stopping condition.
- [Chat](examples/chat.md) demonstrates an interactive conversation through agent communication. The [user communication guide](https://lukejoconnor.github.io/spell/multi-agent#communicating-with-the-user) covers terminal requests (`/ask`), pending collections (`/requests`), and cancellation (`/cancel`).

See the [examples guide](examples/README.md) for the complete runnable set, including sequential, game-loop, and MCP examples.

## Spell language overview

This section is meant to explain key design choices and their rationale. For a practical guide to writing Spell code with examples, I recommend reading the [Spell system prompt](config/prompts/sysprompt-toolcall.txt).

### Relationship with Clojure

Spell is a dialect of Lisp embedded within Clojure. It is implemented in Clojure and copies most of Clojure's semantics. Clojure was chosen because it is a modern Lisp with a powerful concurrency model. Its concurrency features enable the multi-agent runtime. Spell resembles Clojure except when there is a reason to differ.

One deliberate difference is scoping. Clojure's `eval` reads from and writes to the global environment. That is undesirable for Spell self-calls because the language model cannot inspect a hidden global environment, and a parent binding could be overwritten by a child completion. Spell therefore runs each self-call statelessly within its own local environment; only the argument to the self-call and its return value cross the turn boundary. Because of this choice, Spell has little use for closures, which would be unable to pass through the turn boundary; therefore, functions in Spell are dynamically scoped.

Spell also adds several features which are specifically motivated by SPE, and these are described below.

### The completion is the program

A Spell model call receives the beginning of a program as its prompt. The model returns the remaining text. Spell concatenates the prompt and model suffix, parses the result, evaluates it, and returns the program's value.

The primitive that makes this recursive is `!llm-self`. Conceptually:

```clojure
(!llm-self prefix)
```

calls the selected language model with `prefix`, treats the returned suffix as the rest of a Spell program, runs the completed program, and returns its value.

Several turn-producing convenience functions internally call `!llm-self`; these are indicated by a leading `!` (for example, `!call-now` is a common way to call a tool and produce a new turn with the tool call result).

### String literals

Often, the majority of characters in a Spell program will belong to string literals containing prompts, reasoning traces, and tool call results. The point of putting all of this text into the program is so that it can be manipulated programmatically. String literals can be bare value expressions, `def` forms, or comment-like `think` forms: `(think "label" ...)` evaluates its body, then returns `nil`.

### Quines and self-reference

`quine` is the special form that binds its own source code as data:

```clojure
(quine name (pr-str name)) ; => "(quine name (pr-str name))"
```

This first binds to `name` the entire expression as data. Then, it evaluates `(pr-str name)` and returns its value.

### Effect boundary and `eval`

Spell keeps effect functions out of ordinary evaluation. They become available inside an explicit call to `eval`, which uses the same evaluator (`spell-eval`) with effect functions added to its environment. In particular, turn-producing expressions must be evaluated this way. The point of this mechanism is to avoid accidental re-evaluation of effectful expressions. A typical Spell program computes an effectful expression as data and then evaluates it; the logic that computes the effectful expression can later be kept as context, while the expression itself is left as inert data.

### The Spell wrapper

Most live Spell turns use the same outer shape:

```clojure
(quine completion          ; 1. bind the current completion as data
  (eval                    ; 4. evaluate the trailing expression
    (do
      ...                  ; 2. ordinary local computation
      '(effectful-expression)))) ; 3. return quoted trailing expression
```

First, `quine` binds `completion` to the source of the whole form. That gives the program a structured handle on its own current completion. Second, the `do` block performs ordinary local computation; this might often include defining string literals with a prompt and a reasoning trace or some previous tool call results. Third, the last expression of the `do` block is a quoted trailing expression. The quote shorthand `'` denotes the expression as data; it is not evaluated unless passed explicitly to `eval`. Fourth, this expression is evaluated by `eval`.

### Edit markers

A common pattern is that a Spell program produces an edited copy of itself as the prefix of the subsequent turn. Spell applies edit markers when turn-producing helpers prepare that next prefix. This phase is edit time. Spell currently has three forms with edit-time behavior:

- `(prune k)` marks `k` previous sibling expressions, in addition to itself, for removal; think of this as pressing the backspace key:

  ```clojure
  (edit-reopen '(do (+ 1 2) (prune) (+ 2 2)))
  ;; => (do (+ 2 2))
  ```

  The resulting `(do (+ 2 2))` expression evaluates to `4`.

  A `prune` form has no effect at runtime and evaluates to `nil`.

- `rethink` prunes previous sibling expressions, then leaves behind a `think` marker. Like `prune`, it defaults to one previous sibling unless given an explicit count.

- `persist` is used to persist a computed value across turns when the value from which it is computed is pruned or otherwise dropped. At runtime, it is identical to `def`. At edit time, Spell replaces `expr` in `(persist name expr)` with the current value bound to `name`, when one is available. A common pattern is to read a large file and prune the result while persisting the relevant slice.

### Error recovery

Spell first attempts deterministic repair, then either reopens a proven failing trailing expression in place or presents other evaluation and reader errors in a prunable inert recovery turn. See [Error recovery](https://lukejoconnor.github.io/spell/error-recovery) for the full mechanics and recovery prompt.

### Namespaces

Spell organizes many functions into namespaces. Some namespaces are default language namespaces and are always available. Others are optional effect namespaces: the selected agent profile must expose them, and their functions are only available across the effect boundary described above. All namespaces include documentation that the model can access programmatically; some are documentation-only.

Default namespaces:

- `strings`
- `math`
- `builtins`: documentation-only namespace for functions available without a namespace prefix
- `skills`: generated prompt-only namespace containing the discovered Agent Skills catalog. Explicit `$name` activation and implicit description matches use `(!describe skills :name)` to disclose the complete matching `SKILL.md`.

Spell discovers standard `SKILL.md` files and progressively discloses their complete instructions when relevant. See [Agent Skills](https://lukejoconnor.github.io/spell/api#agent-skills) for discovery scopes, authoring, and permissions.

Optional effect namespaces:

- `io` (also `io-read`, `io-write`, and `io-exec`; these form a partition of `io`)
- `web`
- `patterns`: [installable orchestration modules](docs/installable-modules.md) written in editable Spell source; discover/install/source/update/call explicitly, without loading bodies just to use them
- `agents`: asynchronous agents and [communication](#communication-model)
- `globals`: shared bindings across agents
- `workers`: named child-agent entry points, when the selected agent defines them
- `blocking`: helpers for awaiting concurrent work, available only inside of `future` threads

#### MCP server namespaces

Spell can also turn a configured stateless MCP `2026-07-28` server into an effect namespace. Server profiles hold connection and environment-backed authentication settings, while agent profiles select the tools, resources, prompts, completion, and subscriptions exposed to the model. See [MCP server profiles](https://lukejoconnor.github.io/spell/api#mcp-server-profiles).

### Communication model

Spell programs choose when to launch agents, exchange messages, and wait. A synchronous `!llm-self` call evaluates another completion and returns its value. Through the `agents/` namespace, agents can also run concurrently: `send` delivers a message, while `ask` and `spawn-ask` request results from one or more agents. A request returns immediately, allowing the caller to do other work before waiting. Replies are associated with their requests, and a multi-target request collects one result from each target.

Waiting agents can awaken to handle new messages while their requests remain pending. A per-run coordinator tracks requests and wakeups and enforces a waiting order that prevents communication deadlock, assuming fair scheduling and eventual progress of model calls, tools, and evaluator work. When terminal input is enabled, the user participates in the same communication system as `:user`. Agents can also share values through `globals/`.

See [multi-agent communication](https://lukejoconnor.github.io/spell/multi-agent) for operations, examples, message receipt, and the scope of the non-deadlock guarantee.

## Contributing

If you use Spell, please give me feedback or raise issues. AI-written issues are welcome. For AI-written PRs, please include a human-written prompt or task description in the PR message.

## License

Spell is released under the MIT License. See `LICENSE`.
