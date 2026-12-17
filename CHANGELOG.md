# Changelog

## Unreleased: Milestone 1 (2026-12-17)

### Added
- `brain/`: upstream Freefall 0.3.0 (`walidboulanouar/freefall@8fc22dd`) as a git subtree, unchanged.
- `backend/`: Freefall Mobile API 0.1.0. Endpoints: health, me, models, conversations (list, search, read, rename, delete), chat with SSE streaming, task cancel. Bearer-token auth with per-user data, structured errors, request ids, redacted logs, development/staging/production settings with safety checks. Claude via the upstream Anthropic provider; `dev:echo` model for keyless development.
- `android/`: Freefall Mobile app 0.1.0. Splash, onboarding, streaming chat with stop and retry, history with search, rename and delete, settings (server, token, model, theme), connection status, Keystore-encrypted token, dark and light themes, dev/staging/prod flavors.
- `scripts/`: `dev-start.ps1`, `android-build.ps1`, `android-install.ps1`, `android-logcat.ps1`, `android-test.ps1`.
- `docs/`: repository audit, architecture, device-first roadmap, Android and iOS testing guides, test results.
