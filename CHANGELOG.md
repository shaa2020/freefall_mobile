# Changelog

## 0.2.0: Milestone 2a, providers and fallback (2026-12-17)

### Added
- Backend: OpenAI, Google Gemini and OpenRouter models next to Claude, through the upstream Freefall adapters (unchanged). Models installed in Ollama or LM Studio on the server's machine are offered automatically in development (`FFM_LOCAL_PROVIDERS`).
- Backend: provider health checks that list each provider's models (no tokens spent) at startup, every `FFM_HEALTH_INTERVAL_S`, and on `POST /v1/providers/check`; `GET /v1/providers`; model statuses in `GET /v1/models`.
- Backend: fallback to another model when the chosen one fails before writing anything, only with `allow_fallback: true`; never from a local model to a cloud one; a `fallback` event and the answering model on `done` and on stored messages (`fallback_from`). Settings `FFM_FALLBACK_MODELS`, `FFM_MAX_FALLBACKS`.
- App: models grouped by provider with their status, "Check providers again", unavailable models with the reason, the "Use a backup model if the chosen one fails" switch (on by default), and the answering model under each reply.
- `dev-start.ps1`: reports which provider keys are set (names only) and picks the default model from them.

### Changed
- Any 5xx from a provider, including Anthropic's 529 "overloaded", is reported as `provider_unavailable` (retryable).
- Messages table gains `fallback_from`; earlier databases are upgraded in place.
- Versions: backend 0.2.0, app 0.2.0 (version code 2).

## 0.1.0: Milestone 1 (2026-12-17)

### Added
- `brain/`: upstream Freefall 0.3.0 (`walidboulanouar/freefall@8fc22dd`) as a git subtree, unchanged.
- `backend/`: Freefall Mobile API 0.1.0. Endpoints: health, me, models, conversations (list, search, read, rename, delete), chat with SSE streaming, task cancel. Bearer-token auth with per-user data, structured errors, request ids, redacted logs, development/staging/production settings with safety checks. Claude via the upstream Anthropic provider; `dev:echo` model for keyless development.
- `android/`: Freefall Mobile app 0.1.0. Splash, onboarding, streaming chat with stop and retry, history with search, rename and delete, settings (server, token, model, theme), connection status, Keystore-encrypted token, dark and light themes, dev/staging/prod flavors.
- `scripts/`: `dev-start.ps1`, `android-build.ps1`, `android-install.ps1`, `android-logcat.ps1`, `android-test.ps1`.
- `docs/`: repository audit, architecture, device-first roadmap, Android and iOS testing guides, test results.
