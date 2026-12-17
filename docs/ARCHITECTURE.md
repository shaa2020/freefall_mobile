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
| `providers.py` | `ModelRegistry`: allow-list of model ids → `FreefallModel` (upstream provider) or `EchoModel` (dev, no key) |
| `errors.py` | One error body shape: `{error:{code,message,retryable,next_step}}`; maps provider HTTP failures to stable codes |
| `app.py` | Routes, SSE streaming, task registry and cancellation, request ids, redacted logging |

### API (version 1)

| Method | Path | Notes |
|---|---|---|
| GET | `/v1/health` | Public. `{status, version, api_version, env, default_model, default_model_available}` |
| GET | `/v1/me` | Who the token belongs to |
| GET | `/v1/models` | Allowed models and whether each has a key configured |
| GET | `/v1/conversations?q=` | List or search (title and message text) |
| GET / PATCH / DELETE | `/v1/conversations/{id}` | Read with messages, rename, delete |
| POST | `/v1/chat` | `{conversation_id?, message, model?}` → SSE: `task`, `delta`…, then `done`, `error` or `cancelled` |
| POST | `/v1/tasks/{task_id}/cancel` | Stops generation; the partial reply is kept as `cancelled` |

Each user may run at most 3 streams at once. Dropping the connection also cancels the task.

## Android (`android/app/src/main/java/app/freefall/mobile`)

- `data/`: `FreefallApi` (OkHttp, SSE via `SseParser`), DTOs, `ApiException` with user-facing messages, `SettingsRepository` (DataStore plus `SecretStore`), `ConnectionMonitor`.
- `ui/`: `chat`, `history`, `settings`, `onboarding`, `navigation`, `theme`, `components`. ViewModels expose `StateFlow`; screens are stateless Compose.
- `AppContainer` is a small manual dependency container (no DI framework yet).
- Build flavors set `BuildConfig.API_BASE_URL`. Staging and prod point at placeholder `.invalid` hosts until real servers exist, and their network security config forbids cleartext.
- Backups and device transfer are disabled (`allowBackup=false`, the data extraction rules exclude everything), so the token and conversations do not leave the device that way.

## Planned extensions

- Phase 4: more providers through the same `ModelRegistry` (upstream already has the adapters), fallback chains, cost tracking, tool calling built on the upstream decider and safety-gate design.
- Phase 9: replace `auth.py` token lists with accounts and sessions, and SQLite with a multi-tenant database. The `Principal` interface stays the same.
