---
name: spell-setup
description: Set up Spell from a fresh checkout and run the first smoke tests or examples. Use when a user asks to install Spell, get started, verify the CLI, configure provider credentials, choose a first example, or try Spell for the first time.
---

# Spell Setup

Use this skill to make Spell usable from a fresh checkout. Prefer running commands directly and reporting the result.

## Preconditions

Spell needs Java 11+, the Clojure CLI, and either a live provider credential or the test provider.

Check:

```bash
java -version
clojure -Sdescribe
bin/spell -h
command -v spell || true
```

If Clojure is missing on macOS, recommend:

```bash
brew install clojure/tools/clojure
```

If `spell` does not already resolve to this checkout's `bin/spell`, ask the user
whether they want to add this checkout's `bin/` directory to their shell `PATH`.
Do not edit shell startup files without asking. If they say yes, prefer appending
an absolute path entry to the appropriate shell profile and then verify with
`command -v spell` in a fresh shell.

## Provider Setup

For a no-cost smoke test, use the built-in test provider:

```bash
bin/spell -t "Return a short greeting"
```

A request to set up Spell includes configuring and verifying one live provider. Carry setup through to a working model call. Use the provider the user named, even if a different one is already configured.

1. **Discover existing credentials.** Check for file-backed ChatGPT login at `~/.codex/auth.json`, the *names* of providers with entries in `~/.spell/credentials.edn`, and presence of the three API-key environment variables. Use file tests, a local EDN parser that outputs only provider names, and shell presence tests such as `test -n "${ANTHROPIC_API_KEY:-}"`. Keep secret files and values out of tool output. File or variable presence identifies a candidate; the live check establishes usability.
2. **Select the provider.** For an unspecified provider, try the default Codex sign-in first if available. Otherwise use the sole available API provider. If several API providers are available, ask which account the user wants to use; if none is available, guide them through the default Codex login or their preferred API provider. With working Codex file-backed login, setup requires no personal Spell configuration. For a missing or expired subscription login, guide the user through signing in to Codex with ChatGPT.
3. **Reuse keyring entries before asking for a key.** When the user requests keyring setup, check or configure the helper even if an environment key exists. Otherwise, when the selected API provider has neither a configured helper nor an environment key, probe the standard item in the user's keyring. For an unspecified provider, include these probes in discovery when the default login is unavailable. Use `spell/anthropic`, `spell/openai` or `spell/fireworks` as the service and `api-key` as the account. On macOS, check the item metadata with `/usr/bin/security find-generic-password -s spell/anthropic -a api-key >/dev/null`. On Linux with Secret Service, use `secret-tool lookup service spell/anthropic account api-key >/dev/null` and inspect the exit status. A nonzero Linux lookup can mean an access error or a missing item. Before storing a new item, confirm absence through keyring metadata (the Secret Service SearchItems call returns both unlocked and locked object paths) or the keyring UI. If an item is locked, help the user unlock it. Substitute the selected provider. Keep lookup stdout redirected. If the user identifies an existing item under another name, use its identifiers. A locked keyring, denied permission or unavailable service calls for unlocking, granting access or selecting an available helper; preserve the existing item.
4. **Complete missing setup.** When an item exists, wire it up immediately. If the item is missing, help the user store the key once through Keychain Access on macOS or the interactive password prompt of `secret-tool store` on Linux. Use the exact commands and fields in [Install and run](../../../docs/start.md). The agent creates or updates the provider entry in `~/.spell/credentials.edn`, preserving other entries and custom helpers. Use a user-owned directory and regular file, without symlinks or group/other write permission. Confirm before replacing an existing command. Never ask the user to send a key in chat. For a previously configured helper that fails, help fix the reported lookup error.
5. **Verify end to end.** Run one short live greeting with a small budget, for example `bin/spell -b 0.25 -m sonnet "Return a short greeting"` for Anthropic. Use `-m sol` for OpenAI, `-m kimi` for Fireworks, or omit `-m` for Codex. For explicit keyring setup, remove the selected provider’s environment key from the verification subprocess (for example, `env -u ANTHROPIC_API_KEY bin/spell …`). This verifies the requested source. Skip live verification when the user requests offline-only setup. If authentication fails, name the provider and guide the user through correcting that credential, then retry. Report billing, model-access and connectivity errors separately; replacing a key may be unnecessary. Finish with the working invocation.

## First Run

Start with examples that are small and easy to inspect:

```bash
bin/spell -e hello-world
bin/spell -v -e hello-world
bin/spell -e coin-flip
```

Use `-b` for a dollar budget and `-d` for maximum recursive LLM depth when running live examples:

```bash
bin/spell -b 0.25 -d 6 -e hello-world
```

Use `-T` to record a trace when the user wants to inspect execution:

```bash
bin/spell -T -v -e hello-world
```

## References

- `README.md`: human-facing overview and language introduction.
- `AGENTS.md`: source guide, setup commands, and reading order.
- `examples/README.md`: canonical public example list.
- `examples/AGENTS.md`: example-specific agent guidance.
- `config/AGENTS.md`: provider, model profile, and agent profile guide.
