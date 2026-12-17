# Testing on an iPhone

**Status: not started.** The iOS client is Phase 8 in the roadmap, with a first SwiftUI chat build brought forward to Milestone 3. That build checks the shared API contract while Android work is still under way. No iOS code exists yet, and nothing below has been run.

## What it will need

- **A Mac** with a current Xcode. Native iOS apps cannot be built or signed on Windows. Options:
  - your own Mac or a borrowed one
  - a cloud Mac (e.g. MacStadium, AWS EC2 Mac)
  - a CI service with macOS runners (GitHub Actions `macos-*` runners) that builds and uploads to TestFlight. You still need an Apple Developer account for signing.
- **An Apple Account** signed in to Xcode. A free account can install a build on your own iPhone, but the build expires after 7 days and some capabilities (App Groups, Siri, push) are unavailable. The **Apple Developer Program** (paid, yearly) is needed for TestFlight, those capabilities and the App Store.
- **iPhone 16 Pro Max**: Settings → Privacy & Security → **Developer Mode** on (it appears after the phone is first connected to Xcode), then trust the developer certificate under Settings → General → VPN & Device Management.

## How the iPhone will reach the development backend

There is no `adb reverse` on iOS. The planned options:

1. **Same Wi-Fi, PC's LAN address**: run the backend with `--host <LAN address>` and `FFM_API_TOKENS` set (it refuses a non-loopback address without tokens; `dev-start.ps1` binds to loopback only today), and allow an App Transport Security exception in the debug configuration only.
2. **HTTPS staging server** (preferred once it exists): no ATS exceptions at all.

## Planned checks (Phase 11)

Installation and signing, app lifecycle, permissions (microphone, speech), App Intents and Shortcuts, background behavior, voice, network interruptions, privacy controls.

iOS does not allow one app to control other apps the way Android's accessibility service does. The iOS client will offer chat, voice, memory, Shortcuts/App Intents, a share extension and Siri where Apple supports them, and nothing beyond that.
