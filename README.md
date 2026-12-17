# Freefall Mobile

A native Android and iOS AI assistant built on the [Freefall](https://github.com/walidboulanouar/freefall) agent brain.

**Status: Milestone 2a.** A native Android app (Kotlin, Jetpack Compose) chats with a development backend (FastAPI) built on Freefall's provider layer: Claude, OpenAI, Gemini, OpenRouter, and Ollama or LM Studio models on your own PC, with provider health checks and an opt-in backup model when the chosen one fails. Everything is tested here; installation on a real phone is the next check. The iOS client has not been started. See [the roadmap](docs/DEVICE_FIRST_ROADMAP.md) and [test results](docs/TEST_RESULTS.md).

| Chat | Backup model | Models | History |
|---|---|---|---|
| ![Chat](docs/screenshots/06_chat_conversation.png) | ![A backup model answered](docs/screenshots/09_chat_fallback.png) | ![Models by provider](docs/screenshots/10_settings_models.png) | ![History](docs/screenshots/07_history.png) |

## Repository layout

| Path | What |
|---|---|
| `android/` | Native Android app: Kotlin, Jetpack Compose, flavors `dev` / `staging` / `prod` |
| `backend/` | Freefall Mobile API: FastAPI, SSE streaming, per-user conversations |
| `brain/` | Upstream Freefall 0.3.0, unchanged (git subtree). The backend uses its model providers |
| `scripts/` | PowerShell scripts: start the backend, build, install on the phone, logs, tests |
| `docs/` | Audit, architecture, roadmap, testing guides, test results |

## Quick start (Windows + Android phone)

Full steps with phone setup: [docs/ANDROID_TESTING.md](docs/ANDROID_TESTING.md).

```powershell
# window 1: backend (Claude when the key is set, otherwise a keyless echo model)
$env:ANTHROPIC_API_KEY = 'sk-ant-...'      # optional, as are OPENAI_API_KEY, GEMINI_API_KEY,
                                           # OPENROUTER_API_KEY; they stay on your PC
.\scripts\dev-start.ps1

# window 2: phone on USB with USB debugging on
.\scripts\android-install.ps1 -Build

# tests
.\scripts\android-test.ps1 -E2E
```

Requirements: Android Studio (current), Python 3.11+, Git.

## Security model in brief

- Model API keys live only on the server, in environment variables. The app never holds them.
- The app holds only its Freefall access token, encrypted with an Android Keystore key. App backups are off.
- The server scopes every query to the authenticated user. Unauthenticated access exists only in development mode on a loopback address.
- Only the `dev` build can use plain HTTP, and only to `127.0.0.1` / `localhost` / `10.0.2.2`.

More: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).

## License

Freefall Mobile includes the Freefall project, Copyright (c) 2026 Freefall contributors, under the MIT License (`brain/LICENSE`, repeated in [NOTICE](NOTICE)). That notice must stay with any copy or build. A license for the code added in this repository (`android/`, `backend/`, `scripts/`, `docs/`) has not been chosen yet.
