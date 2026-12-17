# Test results

Newest first. "Here" means the Linux cloud container used for development: no phone, no emulator (no KVM), no Mac.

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
