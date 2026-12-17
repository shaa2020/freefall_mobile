# Architecture

```
 Android app (Kotlin, Compose)        iOS app (SwiftUI, Phase 8)
        │  HTTPS (HTTP only to loopback in dev builds)
        │  Bearer token · JSON · Server-Sent Events
        ▼
 backend/  freefall_mobile_api (FastAPI)
   auth ─ settings ─ errors ─ store (SQLite, per user) ─ task registry
        │
        ▼
 brain/  upstream Freefall providers (unchanged)
   anthropic · openai · gemini · openrouter · ollama/lmstudio (openai-compatible) …
        │
        ▼
 model vendor APIs (keys only on the server)
```

## Principles

- **The phone never holds a model key.** Vendor keys live in server environment variables. The phone holds only its own access token for the Freefall API, encrypted with an Android Keystore AES-256-GCM key.
- **The server enforces access.** Every store query filters by the authenticated user, and cancel only reaches that user's own tasks. The app is not trusted to scope data.
- **Upstream stays upstream.** `brain/` is a subtree. The backend wraps it instead of editing it.
- **Environment separation.** `FFM_ENV=development|staging|production` on the server and `dev|staging|prod` flavors on Android. Only `development` accepts unauthenticated requests (one fixed `dev-user`), and only on a loopback bind. Only the `dev` flavor can talk plain HTTP, and only to `127.0.0.1`, `localhost` or `10.0.2.2`.

## Backend (`backend/src/freefall_mobile_api`)

| File | Role |
|---|---|
| `settings.py` | Reads `FFM_*` env vars and refuses unsafe combinations (non-dev with no tokens, the `dev:echo` model in production) |
| `auth.py` | Bearer tokens from `FFM_API_TOKENS` (`user:token,…`, ≥32 chars, constant-time compare). The `principal` dependency is the seam where a real account system plugs in for Phase 9 |
| `store.py` | SQLite `conversations` / `messages`; message status `complete/streaming/cancelled/error`; leftover `streaming` rows become `error` on restart |
| `catalog.py` | Providers the API accepts (Anthropic, OpenAI, Gemini, OpenRouter, DeepSeek, Vercel, Ollama, LM Studio, vLLM, OpenAI-compatible, dev), readable model names, which providers are local, the default model list |
| `health.py` | `HealthMonitor`: lists each provider's models (`GET {base_url}/models`, no tokens spent) to check keys and model ids and to discover local models; records recent failures |
| `providers.py` | `ModelRegistry`: offered models (configured + discovered), their status, the fallback plan, and creation of `FreefallModel` (upstream provider) or `EchoModel` (dev, no key) |
| `errors.py` | One error body shape: `{error:{code,message,retryable,next_step}}`; maps provider HTTP failures to stable codes |
| `app.py` | Routes, SSE streaming, task registry and cancellation, request ids, redacted logging |

### API (version 1)

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/health` | Public. `{status, version, api_version, env, default_model, default_model_available}` |
| GET | `/v1/me` | Who the token belongs to |
| GET | `/v1/models` | Offered models: `id, label, provider, provider_name, local, default, available, status, status_message`, plus the fallback policy |
| GET | `/v1/providers` | Providers in use and their last check |
| POST | `/v1/providers/check` | Check the providers again now (one shared check at most every 15 s); returns providers and models |
| GET | `/v1/conversations?q=` | List or search (title and message text) |
| GET / PATCH / DELETE | `/v1/conversations/{id}` | Read with messages, rename, delete |
| POST | `/v1/chat` | `{conversation_id?, message, model?, allow_fallback?}` → SSE: `task`, `fallback`*, `delta`…, then `done` (with the model that answered), `error` or `cancelled` |
| POST | `/v1/tasks/{task_id}/cancel` | Stops generation; the partial reply is kept as `cancelled` |

Each user may run at most 3 streams at once. Dropping the connection also cancels the task.

### Providers, health and fallback

- **Providers.** Each model is the brain's own `vendor:model` spec and goes through the upstream adapter, unchanged: Anthropic Messages, OpenAI Responses, Gemini `streamGenerateContent`, OpenRouter and Ollama/LM Studio chat completions. Keys come from the server's environment (`ANTHROPIC_API_KEY`, `OPENAI_API_KEY`, `GEMINI_API_KEY`, `OPENROUTER_API_KEY`, optional `OLLAMA_API_KEY`); addresses from `FREEFALL_<VENDOR>_BASE_URL` with upstream's refusal of credentials in URLs and of cleartext to non-loopback hosts.
- **Health.** At startup and every `FFM_HEALTH_INTERVAL_S` (default 300 s; local servers every 30 s) the server lists each provider's models. Model statuses: `ready`, `unknown` (key set, not checked yet), `degraded` (failed in the last 60 s), `not_configured`, `key_rejected`, `unreachable`, `not_found`. Only the first three can be picked.
- **Local models.** In development the server looks for Ollama (`localhost:11434`) and LM Studio (`localhost:1234`) and offers every chat model they list (`FFM_LOCAL_PROVIDERS`, empty to turn off; off by default in staging and production).
- **Fallback.** Only when the request sets `allow_fallback`, and only before the first text of the reply: a reply is never stitched from two models. Triggers: provider unreachable or overloaded (any 5xx, including Anthropic's 529), rate limit, unknown model, rejected key, no key. Not: a bad request, a refusal, a cut-off reply. Order: `FFM_FALLBACK_MODELS`, else the order models are offered in; at most `FFM_MAX_FALLBACKS` (default 2). Never from a local model to a cloud provider, never to a development model, never to a model that is not usable now. Every switch is announced with a `fallback` event and stored on the message (`model`, `fallback_from`), so the app always says which model answered. When every candidate fails the error is `no_model_available`.

## Android (`android/app/src/main/java/app/freefall/mobile`)

- `data/`: `FreefallApi` (OkHttp, SSE via `SseParser`), DTOs, `ApiException` with user-facing messages, `SettingsRepository` (DataStore plus `SecretStore`), `ConnectionMonitor`.
- `ui/`: `chat`, `history`, `settings`, `onboarding`, `navigation`, `theme`, `components`. ViewModels expose `StateFlow`; screens are stateless Compose.
- Settings → Model lists the server's models grouped by provider (local servers marked "on your server"), with a status line for any that failed recently or cannot be used, a "Check providers again" button, and the "Use a backup model if the chosen one fails" switch (on by default, sent as `allow_fallback`). Each reply names the model that wrote it.
- `AppContainer` is a small manual dependency container (no DI framework yet).
- Build flavors set `BuildConfig.API_BASE_URL`. Staging and prod point at placeholder `.invalid` hosts until real servers exist, and their network security config forbids cleartext.
- Backups and device transfer are disabled (`allowBackup=false`, the data extraction rules exclude everything), so the token and conversations do not leave the device that way.

## Planned extensions

- Phase 4 (rest): token and cost tracking per reply and per user, privacy settings (retention, which providers may be used), tool calling built on the upstream decider and safety-gate design.
- Phase 9: replace `auth.py` token lists with accounts and sessions, and SQLite with a multi-tenant database. The `Principal` interface stays the same.
