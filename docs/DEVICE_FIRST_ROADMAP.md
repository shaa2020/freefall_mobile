# Device-first roadmap

Every milestone ends with something you install on the phone and try. A milestone is done only when its automated tests pass and the on-phone checks in `docs/ANDROID_TESTING.md` (or `IOS_TESTING.md`) have been run on the real device.

Legend: ✅ done and verified · 🟡 built and tested here, waiting for the on-phone check · ⬜ not started

## Milestone 0: Repository audit (Phase 0) ✅

Upstream Freefall imported as `brain/`, audited (`docs/REPOSITORY_AUDIT.md`), upstream tests run.

## Milestone 1: First installable Android app + development backend (Phases 1–3) 🟡

- Backend: health, chat with SSE streaming, conversations, search, cancel, task ids, structured errors, bearer auth, per-user data, Claude through the upstream provider. ✅ 17 tests
- Android: splash, onboarding, chat, stop and retry, history, settings, connection status, encrypted token, dark and light themes, three flavors. ✅ 32 JVM tests, including the app driven end to end against a real backend
- PowerShell scripts for setup, build, install, logs and tests. ✅ run with PowerShell 7
- **Open**: install and check on the Pixel 10 Pro XL; first reply from real Claude (needs your API key on your PC); run the scripts under Windows PowerShell 5.1 on Windows itself.

## Milestone 2: Providers and model choice (Phase 4) ⬜

OpenAI, Gemini, OpenRouter, Ollama and LM Studio through the upstream adapters already in `brain/`; per-model health; fallback chain on provider failure; token and cost tracking per message; privacy settings (what is stored, for how long). On the phone: switch models in Settings, watch the cost line, pull the network and see the fallback.

## Milestone 3: First iOS build against the same backend (Phase 8, early) ⬜

A SwiftUI chat client with the Android feature set of Milestone 1, so the API contract is checked on both platforms before it grows. Needs a Mac (see `IOS_TESTING.md`).

## Milestone 4: Tools and structured tasks (Phase 4) ⬜

Tool calling with the upstream safety-gate model: every tool declares whether it reads or changes things; changing tools need an on-phone confirmation; tool output is treated as untrusted text. On the phone: ask for something that needs a tool and approve or decline it.

## Milestone 5: Memory (Phase 5) ⬜

Searchable history on the server; long-term memories saved only after the user approves; view, edit, delete and export; encryption at rest for sensitive fields.

## Milestone 6: Voice (Phase 6) ⬜

Push-to-talk with a visible recording indicator; speech-to-text and text-to-speech; interrupt by tapping; language choice. No always-on listening.

## Milestone 7: Android automation (Phase 7) ⬜

Intents, deep links and app launching first; then an AccessibilityService and NotificationListenerService that the user turns on explicitly, with per-action confirmation for anything sensitive, an always-visible stop control, and an action log. No bypassing Android protections (secure windows, banking apps, lock screen).

## Milestone 8: Public backend (Phase 9) ⬜

Accounts, login, recovery, sessions, a multi-tenant database with server-side isolation tests, per-user settings and memory, usage limits, billing-ready entitlements, audit log, data export, account deletion, monitoring. Staging and prod URLs replace the `.invalid` placeholders.

## Milestone 9: Security hardening and release (Phases 10–12) ⬜

Threat model, prompt-injection tests, rate limits, abuse handling, retention controls, signed release builds, Play internal testing and TestFlight, then store review.
