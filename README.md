# NotifSense Android

![Android](https://img.shields.io/badge/Android-API%2026%2B-3DDC84?logo=android&logoColor=white)
![Target SDK](https://img.shields.io/badge/Target%20SDK-36-0A66C2)
![Kotlin](https://img.shields.io/badge/Kotlin-2.0.21-7F52FF?logo=kotlin&logoColor=white)
![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material3-4285F4)
![PyTorch Lite](https://img.shields.io/badge/PyTorch%20Lite-1.13.1-EE4C2C?logo=pytorch&logoColor=white)
![On-Device Only](https://img.shields.io/badge/Cloud-NO-red)
![Privacy](https://img.shields.io/badge/Notification%20Content-Not%20Stored-success)
![Build](https://img.shields.io/badge/Local%20Build-Passing-brightgreen)

NotifSense is an on-device Android notification intelligence app built with Kotlin + Jetpack Compose.
It combines HAR (PyTorch Mobile), Google Activity Recognition, rule-based logic, personalization, and optional LLM reasoning with safety gating.

## Highlights
- Fully offline: no backend, no network calls.
- HAR model in app assets (`79` input features, `9` labels).
- Optional LLM path (`GGUF`) with timeout, safety checks, fail-safe cooldown, and strict output parsing.
- Safety-first runtime gating (battery, memory, thermal).
- Explainability + timeline + insights + app intelligence + weekly report + suggestions.
- Foreground service architecture with adaptive scheduler and logging/export.

## Runtime Decision Flow
1. `SensorCollector` + `DeviceStateCollector` + `ActivityRecognitionHelper` collect local signals.
2. `ContextEngine` runs HAR (`notifsense_android.ptl`) and outputs context + confidence.
3. `NotificationDecisionEngine` computes rule decision.
4. `PersonalizationEngine` applies adaptive bias.
5. If enabled and safe, `LLMReasoningEngine` is used as tie-break/refiner.
6. `SafetyGuard` and `FailSafe` can degrade/disable expensive paths.
7. Final decision + explainability metadata are logged to Room (`ContextEvent`, trace logs).

## Architecture (Core Modules)
- `app/src/main/java/com/notifsense/core`: context/HAR, scheduler, safety, fail-safe, scoring, reports.
- `app/src/main/java/com/notifsense/sensors`: sensor + activity recognition data collection.
- `app/src/main/java/com/notifsense/notifications`: decision engine + listener path.
- `app/src/main/java/com/notifsense/llm`: runtime wrapper, model installer, reasoning parser.
- `app/src/main/java/com/notifsense/data`: Room + DataStore settings.
- `app/src/main/java/com/notifsense/ui`: Compose screens.
- `app/src/main/cpp`: JNI bridge for llama runtime.

## Screenshots (Mobile Walkthrough)
Captured from the running app on device.

| Insights Dashboard | Timeline |
|---|---|
| ![Insights](docs/screenshots/01_insights.png) | ![Timeline](docs/screenshots/02_timeline.png) |

| App Intelligence | Settings |
|---|---|
| ![Apps](docs/screenshots/03_apps.png) | ![Settings](docs/screenshots/04_settings.png) |

Detailed step-by-step walkthrough: `docs/WALKTHROUGH.md`

## Build and Run

### Requirements
- Android Studio + Android SDK
- NDK `28.2.13676358`
- CMake `3.22.1+`
- JDK 11+ (Android Studio JBR recommended)

### Project SDK Targets
- `compileSdk = 36`
- `targetSdk = 36`
- `minSdk = 26`
- Package: `com.notifsense`
- ABI: `arm64-v8a`

### Build Commands (Windows PowerShell)
```powershell
$env:JAVA_HOME="C:\Program Files\Android\Android Studio\jbr"
Set-Location "C:\Users\adity\AndroidStudioProjects\notifsense"
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:assembleRelease
.\gradlew.bat :app:lintDebug
.\gradlew.bat :app:testDebugUnitTest
```

### Quick Start (Android Studio)
1. Open the project folder in Android Studio.
2. Sync Gradle and confirm NDK `28.2.13676358` is installed.
3. Build and run `app` on an `arm64-v8a` physical device.
4. In app settings, grant:
   - Notification access
   - Activity recognition permission (Android 10+)
5. Start the foreground service from the app home screen.

### Install Debug APK
```powershell
adb install -r .\release\notifsense-v1.0-debug.apk
adb shell am start -n com.notifsense/.MainActivity
```

## Required Permissions
- `android.permission.FOREGROUND_SERVICE` and `android.permission.FOREGROUND_SERVICE_DATA_SYNC`: Foreground runtime execution for inference/scheduler pipeline.
- `android.permission.RECEIVE_BOOT_COMPLETED`: Optional auto-start on reboot when user enables run-on-boot.
- `android.permission.ACTIVITY_RECOGNITION`: Improves context signal quality; app falls back if denied.
- Notification listener binding (`BIND_NOTIFICATION_LISTENER_SERVICE`): User-enabled system setting for notification decisioning.

## Models and Artifact Sizes

### HAR Model (bundled)
| Item | Value |
|---|---|
| File | `app/src/main/assets/notifsense_android.ptl` |
| Size | `142,805 bytes` (`0.14 MiB`) |
| SHA256 | `5f9d1fce00a70a9cfeb6d8b57b5e89b50cb3acea649e94cd3a0ea9afa432dc5a` |
| Input | `float32[1,79]` |
| Output | `float32[1,9]` |

### LLM GGUF Models (runtime installed, not bundled)
| Model | Local file size | Notes |
|---|---:|---|
| `tinyllama-1.1b-chat-v1.0.Q3_K_M.gguf` | `550,819,200 bytes` (`525.30 MiB`) | Default recommended (lower memory) |
| `tinyllama-q4_k_m.gguf` | `667,815,232 bytes` (`636.88 MiB`) | Higher memory |

Target install path in app internal storage:
- `/data/user/0/com.notifsense/files/llm/tinyllama-1.1b-chat-v1.0.Q3_K_M.gguf`

Quick import helper scan paths include:
- `/sdcard/Android/data/com.notifsense/files/Download/`
- `Downloads`-based candidate paths

## APK Artifacts (Included in this repo)

Location: `release/`

| File | Type | Size | Installable |
|---|---|---:|---|
| `release/notifsense-v1.0-debug.apk` | Debug | `75,310,745 bytes` (`71.82 MiB`) | Yes |
| `release/notifsense-v1.0-release-unsigned.apk` | Release unsigned | `57,207,721 bytes` (`54.56 MiB`) | No (needs signing) |
| `release/SHA256SUMS.txt` | Checksums | - | - |

Current SHA256:
- Debug APK: `3e194aeb1c48bfdf5e3d45dbcdbeb30e9a552c4695d8bb5cec1f0b96fc5f4b2c`
- Release unsigned APK: `2d1cfa80965af563b461f5897848457c49840e2e8d6be01164ce83c533c491be`

## LLM Runtime Status (Important)
- JNI bridge structure is present in `app/src/main/cpp/llama_jni.cpp`.
- If `llama.cpp` is not vendored/linked (`app/src/main/cpp/third_party/llama.cpp` missing), backend is reported unavailable.
- App now fails closed for LLM path and falls back to rule/personalization logic safely.

## Safety and Privacy
- No notification text/title/body is persisted in decision logs.
- Safety gates:
  - Battery low threshold (`<15%` and not charging)
  - HAR memory threshold (`<900MB`)
  - LLM memory threshold (`<1.5GB`)
  - Thermal threshold (`>=42C`)
- Fail-safe:
  - Temporary cooldown after LLM failures
  - Permanent disable after repeated failures until user re-enables

## GitHub CI
CI workflow added: `.github/workflows/android-ci.yml`

It runs:
- `:app:assembleDebug`
- `:app:lintDebug`
- `:app:testDebugUnitTest`

## Verification Snapshot
Validated locally on **February 27, 2026** using Windows Gradle wrapper:
- `:app:assembleDebug` passed
- `:app:testDebugUnitTest` passed (`11` tests, `0` failures)
- `:app:lintDebug` passed (warnings only)
- `:app:assembleRelease` passed

## Troubleshooting
- `JAVA_HOME is not set`: Set `JAVA_HOME` to Android Studio JBR, then run Gradle from PowerShell.
- `Native build errors`: Verify NDK `28.2.13676358` and CMake availability in SDK Manager.
- `LLM backend unavailable`: Confirm GGUF model is installed and `app/src/main/cpp/third_party/llama.cpp` is present in your build.
- `No decisions shown`: Confirm notification access is enabled in system settings and foreground service is running.

## Suggested Release Process
1. Keep model files out of APK.
2. Publish only installable debug or properly signed release APK.
3. Attach `release/SHA256SUMS.txt` to GitHub release.
4. Tag version and upload screenshots in `docs/screenshots/`.

## License
No OSS license file is currently included. By default, rights are reserved until a `LICENSE` file is added.
