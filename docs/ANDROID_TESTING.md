# Testing on an Android phone (Windows)

These steps take a Windows PC and a Pixel (tested target: Pixel 10 Pro XL) from nothing to the app running on the phone and talking to a backend on your PC over USB.

## 1. One-time setup on the PC

1. **Android Studio**, a current release (it must support Android Gradle Plugin 9.5). Install it, open it once and finish the setup wizard. This installs the Android SDK in `%LOCALAPPDATA%\Android\Sdk` and a bundled JDK. The scripts find both on their own.
2. In Android Studio, **File → Open** the `android` folder of this repository and let the Gradle sync finish. If it offers to install SDK Platform 37.2 or build tools, accept.
3. **Python 3.11 or later** from python.org. Tick "Add python.exe to PATH". (`py -3 --version` should work.)
4. **Git**, to clone the repository.
5. Let PowerShell run the repository's scripts (once, per user):
   ```powershell
   Set-ExecutionPolicy -Scope CurrentUser RemoteSigned
   ```
   If you downloaded the repository as a ZIP rather than cloning it, also run `Get-ChildItem -Recurse .\scripts | Unblock-File`.

## 2. One-time setup on the phone

1. **Settings → About phone → Build number**: tap it 7 times to turn on Developer options.
2. **Settings → System → Developer options → USB debugging**: on.
3. Connect the phone with a USB cable. On the phone, accept **Allow USB debugging?** for this computer (tick "Always allow").
4. Check from PowerShell:
   ```powershell
   & "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" devices
   ```
   You should see one line ending in `device`. `unauthorized` means the prompt on the phone was not accepted. No line at all usually means a charge-only cable, or Windows lacks the driver (Android Studio → SDK Manager → SDK Tools → Google USB Driver).

## 3. Every session

Open two PowerShell windows in the repository folder.

**Window 1: backend.**
```powershell
# Optional: real AI replies. Set the keys you have; they stay on your PC and are never put in the app.
$env:ANTHROPIC_API_KEY  = 'sk-ant-...'   # Claude
$env:OPENAI_API_KEY     = 'sk-...'       # OpenAI
$env:GEMINI_API_KEY     = '...'          # Google Gemini
$env:OPENROUTER_API_KEY = 'sk-or-...'    # OpenRouter
.\scripts\dev-start.ps1
```
The first run creates `backend\.venv` and installs dependencies. The script says which keys it found (never their values) and makes the first of Claude, OpenAI, Gemini and OpenRouter that has a key the default model. With no key, the server uses `dev:echo`, which repeats your message word by word, so you can test the app without spending anything.

**Local models.** If [Ollama](https://ollama.com) or [LM Studio](https://lmstudio.ai) runs on the same PC (Ollama on port 11434; in LM Studio, start its local server on port 1234), the models installed there appear in the app's model list within 30 seconds, under "on your server". The conversation then stays on your PC. A local model never hands over to a cloud model, even with the backup switch on. The script also runs `adb reverse tcp:8000 tcp:8000` for each connected phone, so the app's `127.0.0.1:8000` reaches your PC. Leave this window open.

**Window 2: build, install, start.**
```powershell
.\scripts\android-install.ps1 -Build
```
This builds the dev debug APK, installs it with `adb install -r`, sets `adb reverse`, checks that the backend answers, starts the app, and fails if the app's process is gone or the crash log has entries. The APK path is read from Gradle's own output metadata (`android\app\build\outputs\apk\dev\debug\app-dev-debug.apk`).

Logs while you test:
```powershell
.\scripts\android-logcat.ps1          # live, app process only
.\scripts\android-logcat.ps1 -Dump    # print what is there and exit
```

Automated tests (no phone needed):
```powershell
.\scripts\android-test.ps1            # backend pytest + Android JVM tests
.\scripts\android-test.ps1 -E2E       # also runs the real app against a temporary backend
.\scripts\android-test.ps1 -E2E -Device   # and installs, starts and crash-checks on the phone
```

Doing it by hand instead of with the scripts:
```powershell
cd android
.\gradlew.bat :app:assembleDevDebug
adb install -r -t app\build\outputs\apk\dev\debug\app-dev-debug.apk
adb reverse tcp:8000 tcp:8000
adb shell am start -n app.freefall.mobile.dev/app.freefall.mobile.MainActivity
```

## 4. What to check on the phone

| # | Check | Expected |
|---|---|---|
| 1 | First start | Parachute splash, then 3 introduction pages; **Get started** opens the chat |
| 2 | Connection badge (top bar) | **Connected** within a few seconds. Stop the backend: it changes to **Offline** |
| 3 | Send "hello" | Typing dots, then the reply appears in pieces, then the input is ready again |
| 4 | Stop | Send a long request; tap ■ while it streams. The partial reply stays, marked **Stopped** |
| 5 | Error | Stop the backend and send. A clear message with **Retry**; start the backend, tap **Retry** |
| 6 | History (menu) | Conversations listed newest first; search; long-press to rename; delete asks first |
| 7 | Settings | Server address (dev builds only), model list from the server, theme Follow system/Light/Dark |
| 8 | Dark mode | Switch the phone to dark: the app follows unless a theme is chosen in Settings |
| 9 | Rotation and keyboard | Rotate during a reply; the keyboard does not cover the input |
| 10 | Kill and reopen | Swipe the app away and reopen: no introduction, the last conversation can be opened from History |
| 11 | Copy | Long reply → copy icon → paste elsewhere |
| 12 | Model list | Settings → Model: models grouped by provider; models whose provider has no key are under **Unavailable (n)** with the reason; **Check providers again** refreshes |
| 13 | Switch model | Pick another model, send: the caption under the reply names that model |
| 14 | Backup model | Start the backend with a wrong Claude key and a real key for another provider (e.g. `$env:ANTHROPIC_API_KEY='sk-ant-wrong'`, plus `OPENAI_API_KEY`). Claude becomes the server default, and Settings lists it under **Unavailable** with "Anthropic refused the server's API key". Keep the model on the server default and send: the reply comes from the other provider, captioned **Answered by …: Claude Opus 5.5 was unavailable** |
| 15 | Backup off | Turn off **Use a backup model if the chosen one fails** and repeat 14: a clear error instead, no other provider is used |
| 16 | Local model (optional) | With Ollama running and a model pulled (`ollama pull llama3.2`), it appears under **Ollama · on your server** and answers |

Report anything odd with the output of `.\scripts\android-logcat.ps1 -Dump`.

## Wireless instead of USB

Developer options → **Wireless debugging** → **Pair device with pairing code**, then `adb pair <ip>:<port>` and `adb connect <ip>:<port>`. `adb reverse` works over wireless debugging too, so the steps above are unchanged.

## Build variants

| Flavor | App id | Server | Plain HTTP |
|---|---|---|---|
| dev | `app.freefall.mobile.dev` | `http://127.0.0.1:8000` (changeable in Settings to 127.0.0.1, localhost or 10.0.2.2) | Loopback only |
| staging | `app.freefall.mobile.staging` | placeholder `https://staging-api.freefall.invalid` | Never |
| prod | `app.freefall.mobile` | placeholder `https://api.freefall.invalid` | Never |

The three can be installed side by side. Staging and prod release builds are minified and **unsigned** until a release keystore is set up (Phase 12, before Play upload). The `applicationId` must be final before the first Play Store upload.
