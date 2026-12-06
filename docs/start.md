# Install and run

Get from a fresh checkout to a locally running Spell program. Java and Clojure are runtime prerequisites; Node is used only to build this documentation site.

## Prerequisites

- Java 11 or newer
- [Clojure CLI](https://clojure.org/guides/install_clojure)
- A provider credential for model-backed runs, or the built-in test provider for a smoke test

On macOS:

```bash
brew install clojure/tools/clojure
```

Clone the repository:

```bash
git clone https://github.com/lukejoconnor/spell.git
cd spell
```

No application build step is required. `bin/spell` invokes the Clojure CLI entry point.

## Verify the checkout

These commands make no model API call:

```bash
bin/spell -h
bin/spell -t "Return a short greeting"
```

The test provider verifies Java, Clojure dependencies, argument parsing, and evaluator wiring.

## Run a model-backed task

The CLI defaults to GPT-6 Astra through your Codex subscription. Sign in to Codex with ChatGPT. Spell reads the saved access token and account ID from `~/.codex/auth.json`; this path requires file-backed Codex login. Then run:

```bash
bin/spell "Inspect the examples directory and suggest one program to run."
```

Select another configured provider with `-m`; run `bin/spell -h` for the options in your checkout.

## API keys from your existing secret store

For direct Anthropic, OpenAI, or Fireworks API access, you can store the API key in your keyring. Set this up once per provider and computer. If you're using the default Codex sign-in, you can skip this section.

**Using a coding agent?** Ask it to “use the `spell-setup` skill to set up Anthropic with my keyring.” The agent checks existing credentials and the standard keyring item first, configures the lookup when needed, and verifies the provider with a short live call. If a new key is needed, enter it directly in your keyring. For manual setup, follow the example for your platform below.

### macOS Keychain

1. Open **Keychain Access**, select your login keychain, and create a new password item. Set **Keychain Item Name** to `spell/anthropic`, **Account Name** to `api-key`, and enter the Anthropic key in **Password**.
2. Run `mkdir -p ~/.spell` and save the following in `~/.spell/credentials.edn`. If the file exists, add the entry to the existing map.

```clojure
{:anthropic {:api-key-command ["/usr/bin/security" "find-generic-password"
                               "-s" "spell/anthropic" "-a" "api-key" "-w"]}}
```

### Linux Secret Service

1. If your key is already in the keyring, reuse its item attributes in the lookup below. To create a new item in a desktop Secret Service keyring, run the following command and enter the key at its password prompt. The store command updates an existing item with matching attributes. On Debian or Ubuntu, `secret-tool` comes from the `libsecret-tools` package.

```bash
secret-tool store --label="Spell Anthropic API key" service spell/anthropic account api-key
```

2. Run `mkdir -p ~/.spell` and save the following in `~/.spell/credentials.edn`, adding the entry to the existing map if you already have one. Use the path from `command -v secret-tool` if your installation is elsewhere.

```clojure
{:anthropic {:api-key-command ["/usr/bin/secret-tool" "lookup"
                               "service" "spell/anthropic" "account" "api-key"]}}
```

On a headless machine you can use your existing secret manager's CLI in the same way. Configure its absolute executable path and arguments for reading one secret.

### First run

```bash
bin/spell -m sonnet "Return a short greeting."
```

When Spell initializes the Anthropic provider, it runs the helper and reads its output directly. Your keyring may ask you to unlock it or approve access. Running the lookup command yourself would print the key.

For OpenAI or Fireworks, substitute `:openai` or `:fireworks` and a matching item name in the setup above. Try `-m sol` for OpenAI or `-m kimi` for Fireworks. If you already use `ANTHROPIC_API_KEY`, `OPENAI_API_KEY`, or `FIREWORKS_API_KEY`, that setup also works. See [credential resolution](./api.md#personal-api-key-helpers) for precedence, custom endpoints and helper errors.

## Try an example

```bash
bin/spell -e hello-world
bin/spell -e coin-flip
bin/spell -e twenty-questions -d 40
```

| Example | What it demonstrates |
| --- | --- |
| [Hello world](https://github.com/lukejoconnor/spell/blob/main/examples/hello-world.md) | A minimal self-call |
| [Coin flip](https://github.com/lukejoconnor/spell/blob/main/examples/coin-flip.md) | Recursion and a programmatic stopping condition |
| [Twenty questions](https://github.com/lukejoconnor/spell/blob/main/examples/twenty-questions.md) | A multi-agent game loop |
| [Telephone](https://github.com/lukejoconnor/spell/blob/main/examples/telephone.md) | Sequential agent relay |
| [Auction](https://github.com/lukejoconnor/spell/blob/main/examples/auction.md) | Parallel agent fan-out |
| [Chat](https://github.com/lukejoconnor/spell/blob/main/examples/chat.md) | Interactive agent communication |
| [MCP everything](https://github.com/lukejoconnor/spell/blob/main/examples/mcp-everything.md) | A local MCP integration |

The [examples index](https://github.com/lukejoconnor/spell/blob/main/examples/README.md) lists every bundled program and command.

## Preview this documentation locally

Node is documentation tooling only; it is not a Spell runtime dependency.

```bash
npm ci
npm run docs:dev       # development server
npm run docs:build     # production build
npm run docs:preview   # serve the production build
```

The development and preview commands print the local URL. `npm run docs:check` also checks conflict markers and the production build.

## Next

Read [How Spell works](./language-overview.md) to understand why a completion is a program, or go to [capabilities](./capabilities.md) to choose what an agent can do.
