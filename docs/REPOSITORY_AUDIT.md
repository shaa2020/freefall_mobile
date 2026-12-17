# Repository audit: upstream Freefall

Audited on 2026-12-17. Source: `walidboulanouar/freefall` at commit `8fc22dd` (version 0.3.0), imported unchanged into `brain/` with `git subtree --squash`. The upstream MIT license and copyright notice ("Copyright (c) 2026 Freefall contributors") are kept in `brain/LICENSE` and repeated in the root `NOTICE`.

## What upstream Freefall is

A desktop computer-use agent, mainly for macOS, with Windows and Linux clients. You speak or type a request. The agent watches the screen, decides on mouse and keyboard actions, checks each one against a safety gate, and carries it out. It is not a chat assistant and has no server-side multi-user model: one person, one computer.

| Area | Location | What it does |
|---|---|---|
| Python brain | `brain/src/freefall/` | CLI, config, agent loop, providers, safety, tasks, MCP. Python ≥3.11, packaged as `freefall` |
| Model providers | `providers/` | One adapter per vendor, raw `httpx`, no vendor SDKs. `get_provider("vendor:model", Config())`. Vendors: anthropic/claude, openai, openai-realtime, gemini, gemini-live, gemini-computer-use, openrouter, deepseek, vercel, openai-compatible (also ollama, lmstudio, vllm), chatgpt/codex, fake |
| Provider contract | `providers/base.py` | `Provider.stream(messages, …)` yields text deltas; `StreamTiming` (tokens, truncation); `ProviderError(status, retry_after)`; `blip_delay` and `next_step` for retries and user hints |
| Key handling | `config.py`, `redact.py` | Keys come from environment variables (`ANTHROPIC_API_KEY`/`CLAUDE_API_KEY`, `OPENAI_API_KEY`, …); `redact` removes them from logs |
| Decision engine | `decide/` | Structured "next action" deciders (Gemini, OpenAI, local, Nemotron, a fake one for tests) |
| Planner / agent loop | `brain/loop.py`, `brain/prompt.py`, `brain/stream_guard.py` | Screenshot → model → command stream → safety gate → executor |
| Task execution | `act/` (macOS Quartz/AX, Windows), `point/`, `capture/` | Mouse, keyboard, accessibility tree, screen capture. Desktop only |
| Safety gate | `safety/gate.py`, `killswitch.py`, `egress.py`, `acting.py`, `terminal.py` | Allow / confirm / deny every command: hard deny rules, always-confirm rules, risk score from the decider, risky-word floor. Kill switch and an egress allow-list |
| Tasks / routines | `tasks/`, `server/routines.py` | Saved routines in SQLite |
| Live voice | `live/`, `audio/` | Realtime voice sessions (OpenAI Realtime, Gemini Live, Qwen), VAD, STT |
| MCP | `mcp/__init__.py` | FastMCP server exposing Freefall to other agents, with a bearer token |
| Session server | `server/` | Local WebSocket protocol between the desktop app and the brain (`protocol/`) |
| Native apps | `app/` (Swift, macOS), `clients/linux`, `clients/protocol` | Desktop UI clients |

## Tests

`pytest` in `brain/` (Python 3.13, Linux container): **5022 passed, 49 skipped, 2 failed**. Both failures come from the environment, not the code:

- `test_doctor_data_folder` expects `chmod 0500` to block writes, but the container runs as root.
- One `test_pointer` case expects a specific error type, and the sandbox's IPv6 proxy raises a different `OSError`.

The Swift app was not built (no Mac).

## Reuse decisions

| Module | Decision | Why |
|---|---|---|
| `providers/` + `config.py` + `redact.py` | **Reused as is** (installed with `pip install --no-deps -e brain`, needs only `httpx`) | Already multi-vendor, streaming, no SDK lock-in; this is the "AI provider interface" for the mobile backend |
| `safety/gate.py` design | **Reused later** (Phase 7/10) | Its allow / confirm / deny model with an always-confirm floor fits phone automation and tool calls; the desktop-specific rules do not |
| `decide/`, `brain/loop.py` | **Reused later** (Phase 4/7) for tool calling and structured tasks | Desktop screen-action vocabulary needs an Android equivalent first |
| `tasks/` | Reference only | Single-user SQLite; the mobile backend needs per-user storage |
| `mcp/` | Reference for Phase 4 tools | |
| `act/`, `capture/`, `point/`, `audio/` (desktop devices), `server/`, `app/`, `clients/` | **Not reusable on phones** | macOS/Windows APIs, local desktop WebSocket protocol |
| `live/` | Candidate for Phase 6 (voice) | Realtime voice adapters are platform-neutral Python |

Upstream code is not modified. Mobile-specific code lives in `backend/`, `android/` and later `ios/`. To pull a newer upstream: `git subtree pull --prefix=brain upstream main --squash`.

## Known upstream gaps relevant to mobile

- The Anthropic adapter does not report a `refusal` stop reason as a distinct outcome; a refused reply shows up as a short or empty answer.
- Providers have no notion of a user or tenant; the backend adds that.
