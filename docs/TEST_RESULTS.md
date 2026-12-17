# Test results

Newest first. "Here" means the Linux cloud container used for development: no phone, no emulator (no KVM), no Mac.

## 2026-12-17: Milestone 2a (providers, health checks, fallback)

### Automated

| Suite | Command | Result |
|---|---|---|
| Backend | `pytest` in `backend/` | **39 passed** (17 from Milestone 1, 22 new) |
| Provider paths | `tests/test_provider_paths.py` | Passed: OpenAI Responses, Gemini `streamGenerateContent` and OpenRouter chat completions through the upstream adapters, against local stand-ins of each API; streamed text and token usage stored; each key sent only in its vendor's header (`authorization`, `x-goog-api-key`, `x-api-key`), never in a URL or a response. Ollama models discovered (embedding models left out) and answering. A rejected Claude key is reported and fallback moves to OpenAI |
| Fallback rules | `tests/test_fallback.py` | Passed: backup answers when the chosen model fails first; at most `max_fallbacks`; none unless the client asks; none after text was written; local → cloud never; dev models never; providers without a key skipped; operator order followed; all failing → `no_model_available`; a failed model is `degraded` for 60 s |
| Settings, migration | `tests/test_api.py` | Passed: unknown providers refused, local discovery only in development unless asked; a Milestone 1 database is upgraded in place |
| Android JVM | `gradlew :app:testDevDebugUnitTest` | **42 passed**: new tests for the `fallback` event and `allow_fallback` request field, model status parsing (and older servers), provider re-check, model grouping, view-model labels and the app flow below |
| Android app flow | `AppFlowTest.backupModelIsNamedAndModelsAreGroupedByProvider` | Passed: the real app against a scripted server: the reply is captioned "Answered by GPT-6 Luna: Claude Opus 5.5 was unavailable"; the app sent `allow_fallback: true`; Settings groups models by provider with statuses (screenshots `09_chat_fallback`, `10_settings_models`) |
| All via script | `scripts/android-test.ps1 -E2E -Screenshots` | `All requested tests passed` |

### Builds

| Build | Result |
|---|---|
| `assembleDevDebug` | ✅ `app-dev-debug.apk`, 38.9 MB, version 0.2.0 (code 2) |
| `assembleProdRelease` | ✅ `app-prod-release-unsigned.apk`, 3.4 MB |

### Manual checks here

- Real server, health loop: providers without keys `not_configured`; Ollama and LM Studio `unreachable` (not installed here); OpenAI `unreachable` (this environment's network blocks api.openai.com); no key value in the log; the loop stops cleanly at shutdown.
- `dev-start.ps1` with only `GEMINI_API_KEY` set: reports "Google Gemini: key found in GEMINI_API_KEY" and makes `gemini:gemini-3.1-flash-lite` the default, without printing the key.

### Not yet verified

- ❌ On the phone (no device can be attached here).
- ❌ Real replies from Claude, OpenAI, Gemini or OpenRouter, and real model-list checks against them: no keys, and this environment cannot reach those hosts. The default model ids (`gpt-6-astra`, `gpt-6-luna`, `gemini-3.1-pro-preview`, `gemini-3.1-flash-lite`, the OpenRouter ids) come from upstream Freefall and the vendors' docs; the health check marks any the provider does not list as "not found".
- ❌ Real Ollama / LM Studio (exercised only against a stand-in).

## 2026-12-17: Milestone 1 (first Android app + development backend)

### Automated

| Suite | Command | Result |
|---|---|---|
| Upstream Freefall brain | `pytest` in `brain/` | 5022 passed, 49 skipped, **2 failed**: both from the container (root ignores `chmod 0500`; proxy IPv6 error type). See `REPOSITORY_AUDIT.md` |
| Backend | `pytest` in `backend/` | **17 passed** |
| Backend, real Claude code path | `tests/test_claude_path.py` | Passed: the upstream Anthropic adapter, run against a local fake of the Messages API streaming endpoint, sends `x-api-key`, model `claude-opus-5-5` and the system prompt; streamed text and token usage (42 in / 5 out) are stored |
| Android JVM: unit | `gradlew :app:testDevDebugUnitTest` | SSE parser 5, API client against MockWebServer 9, URL validation 3, Markdown 4, chat view model 8: **29 passed** |
| Android JVM: app flows (Robolectric, API 36, Pixel-size screen) | same | **3 passed**: onboarding → chat → offline error; dark theme; the full app against a real backend on 127.0.0.1:8000 (`-Pe2e`) |
| All of the above via script | `scripts/android-test.ps1 -E2E` (PowerShell 7.7.1, Linux) | `Android JVM tests: 32 run, 0 failed, 0 skipped` · `All requested tests passed` |

### Builds

| Build | Result |
|---|---|
| `assembleDevDebug` | ✅ `app/build/outputs/apk/dev/debug/app-dev-debug.apk`, 36.9 MB |
| `assembleProdRelease` (R8 minify + resource shrinking) | ✅ `app/build/outputs/apk/prod/release/app-prod-release-unsigned.apk`, 3.3 MB; manifest checked with `aapt2`: package `app.freefall.mobile`, network security config set, not debuggable |

### Manual checks here

- Real `uvicorn` server: `/v1/health`, streamed chat, and a client disconnect mid-reply → the task is cancelled and the partial text is saved as `cancelled`.
- Server refuses to start in `production` without tokens (exit 2), and refuses a `0.0.0.0` bind while unauthenticated dev mode is on (exit 2).
- Screens reviewed from Robolectric renders (`docs/screenshots/`): onboarding, streamed conversation, send failure, dark chat, dark settings, history.
- Scripts: `dev-start.ps1` (setup + serve), `android-build.ps1` (debug APK; Android Studio JDK fallback tested with no Java on PATH), `android-test.ps1`, `android-install.ps1` with no phone attached (fails with the "No phone found" guidance, as intended).

### Not yet verified

- ❌ **Install and run on the Pixel 10 Pro XL**: no phone can be attached to the cloud container. Run `docs/ANDROID_TESTING.md` §3–4.
- ❌ A reply from the real Claude API: no API key is used in this environment.
- ❌ Scripts under Windows PowerShell 5.1 on Windows (written for it, run here only with PowerShell 7 on Linux).
- ❌ iOS: not started.
