# Attune — Same Phone, Just Smarter

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android_14%2B-green.svg)](apps/mobile)
[![Framework](https://img.shields.io/badge/Framework-Expo%20%7C%20React%20Native%20%7C%20Kotlin-black.svg)](apps/mobile)
[![On-Device ML](https://img.shields.io/badge/ML-ONNX%20Runtime%20%7C%20MediaPipe-purple.svg)](models)
[![Federated Learning](https://img.shields.io/badge/FL-FastAPI%20%7C%20Flower-orange.svg)](server/fl)

An installable, privacy-preserving, on-device Android prototype developed for **Design Thinking & Innovation (DTI)**.

---

## Why Attune?

Modern smartphones generate constant friction because they treat every moment and every message the same way:

- **Important updates get buried** inside noisy college WhatsApp/Telegram groups.
- **Keyboards miss Hinglish** and code-switched campus vocabulary unless they upload keystrokes to the cloud.
- **Static Do Not Disturb** ignores live context (classes, exams, transit, meetings).
- **Screen-time counters** treat passive/propped screen-on time the same as active visual attention.
- **Static ring volume** blasts in a quiet library and disappears in a noisy corridor.

**Attune** unifies five ambient-intelligence capabilities around a single continuous loop:

> **Sense -> Understand -> Adapt -> Protect -> Care**

Rather than mockups or cloud-dependent demos, Attune is engineered as a real Android system application: reading real OS and hardware signals, performing real system actions, and running all sensitive inference directly on the device.

---

## The 5 Capabilities & Team Ownership

| # | Capability | Team | Real Android Signal | Real System Action | Privacy Boundary |
|---|---|---|---|---|---|
| **1** | **Priority Inbox** | Aman, Prince | `NotificationListenerService`, latest-message English/Hinglish NLP (`distiluse-base-multilingual-cased-v2` ONNX + rules), sender reply history | Holds low-value chatter in a quiet encrypted digest; re-alerts urgent messages on a priority channel with `Reply` / `Mark as read` forwarding | Notification text and contact graphs never leave the phone; stored with Android Keystore AES-256-GCM |
| **2** | **Attune Keyboard** | Riya, Shreya | Typing patterns, Hinglish / code-switching lexicons | System `InputMethodService` keyboard with on-device n-gram personalization and transliteration | Keystrokes stay on-device; password and opt-out editors blocked (`SecureEditorPolicy`); optional FL syncs clipped, DP-noised deltas only |
| **3** | **Smart Focus** | Rahul, Yash | Activity recognition, Calendar busy windows, Wi-Fi/place anchors, foreground usage, OCR/ICS timetable import | Real DND switching (`NotificationManager.setInterruptionFilter` & policy) with transaction-safe restore | Context history stored locally in encrypted storage |
| **4** | **True Screen Time** | Tushar, Rakesh | `UsageStatsManager` baseline + duty-cycled front-camera gaze (MediaPipe Face Landmarker) + motion/proximity fallback | Separates *active attention* from *passive glance* screen time; labels fallbacks honestly as estimates | Camera frames are processed in-memory and discarded immediately; zero frames saved or uploaded |
| **5** | **Ambient Volume** | Omprakash, Varshith | Microphone dB sampling, acoustic environment classification, scheduled place profiles | Dynamic ring/notification volume adaptation (`AudioManager`) with hysteresis and headphone/ringer-mode guards | Audio buffers exist in-memory for 1 second max; only summary dB and environment class are retained |

---

## System Architecture

Attune separates persistent, battery-aware Android sensing (Kotlin) from the editorial user interface (React Native & Expo Modules):

```text
+---------------------------------- Android Platform ----------------------------------+
|                                                                                      |
|   AttuneNotificationListener      AttuneInputMethodService      AndroidAmbientService|
|   (NotificationListenerService)   (System IME Keyboard)         (AudioRecord / dB)   |
|                                                                                      |
|   AndroidUsageStatsSource         CameraAttentionService        ContextSnapshot      |
|   (UsageStatsManager)             (Front Camera Gaze)           (Activity / Place)   |
|                                                                                      |
+------------------------------------------+-------------------------------------------+
                                           |
                                           v
+--------------------------- @attune/native (Kotlin Module) ---------------------------+
|                                                                                      |
|   - Urgency NLP, ONNX Intent Head & Fusion  - Interruptibility Engine (0-100)        |
|   - Hinglish Token Learner & Keystore       - Ambient Volume Decibel & Profile Map   |
|   - Gaze & Attention Classifier             - Encrypted History Store & Event Hub    |
|                                                                                      |
+------------------------------------------+-------------------------------------------+
                                           | Event Emitter & Native AsyncFunctions
                                           v
+---------------------------- React Native App (Expo SDK 58) --------------------------+
|                                                                                      |
|   - Today / Live Context Dashboard          - Real-time Native State Sync & Hydration|
|   - Per-Feature Controls & Explanations     - Permission & Honest Degradation Flows  |
|   - Weekly Care & Attention Reports         - Shared Design Tokens & Reanimated UI   |
|                                                                                      |
+------------------------------------------+-------------------------------------------+
                                           ^
                                           | (Optional: Opt-in, at night, on Wi-Fi)
                                           | Clipped Numeric Gradients + DP Noise
                                           v
+------------------------ Federated Learning Server (server/fl) -----------------------+
|                                                                                      |
|   - FastAPI + Flower FedAvg aggregation     - DP noise declaration verification      |
|   - 2-client minimum threshold per round    - Zero text, keystrokes, or raw payloads |
|                                                                                      |
+--------------------------------------------------------------------------------------+
```

---

## Engineering & Privacy Principles

1. **On-Device Exclusivity**: Raw notification bodies, keystrokes, camera frames, and audio waveforms never leave the device.
2. **Fail-Safe & Honest Abstention**: Uncertain or unverified notifications (e.g., ambiguous replies, bundled unread threads, or missing open-original intents) remain untouched in the source app rather than risking a missed message.
3. **Graceful Permission Degradation**: Denying Camera, Microphone, Usage Access, or Notification Access transitions the affected feature into an honest, clearly labeled fallback mode — never crashing and never nagging.
4. **Encrypted Local Persistence**: Held/priority notifications and learned keyboard tokens are encrypted at rest with Android Keystore (`AES/GCM/NoPadding`) and expire automatically.

---

## Verified Testing & Quality Evidence

Attune is verified across four automated layers on macOS + Android 15 (`attune_api35` emulator):

| Verification Layer | Scope | Command | Observed Result |
|---|---|---|---|
| **TypeScript, Lint & Emoji Guard** | Strict TS, ESLint, 27 Vitest suites across all features | `cd apps/mobile && npm run typecheck && npm test && npm run lint` | **191 / 191 tests passed** (376 files emoji-clean) |
| **Kotlin JVM Unit Tests** | 62 test classes across all 5 native modules (`notification`, `keyboard`, `focus`, `dnd`, `context`, `attention`, `ambient`, `history`) | `cd apps/mobile/android && ./gradlew :attune-native:testDebugUnitTest` | **676 / 676 executions passed** (0 failed, 0 skipped) |
| **Android Instrumented Tests (`androidTest`)** | Real Android 15 OS: Priority Inbox ONNX/Keystore/`REPOST_ATTUNE` suite (6 tests verified at `5f8f148`), plus Focus/Attention/Ambient/Keyboard tests (11 total `@Test`s) | `cd apps/mobile/android && ./gradlew :attune-native:connectedDebugAndroidTest` | **6 / 6 Priority Inbox instrumented tests passed** |
| **Emulator E2E (`adb` + `dumpsys`)** | Live `NotificationListenerService`, digest holding, `KEEP_ORIGINAL`, `am kill` restart recovery, Doze + `rare` standby bucket | `./apps/mobile/modules/attune-native/android/scripts/notify-emulator-e2e.sh` | **8 / 8 checks passed** |
| **Unified All-Features Runner** | Runs all automated layers sequentially | `./scripts/test-all.sh` | Automated end-to-end verification |
| **Federated Learning Server** | API security, FedAvg aggregation, DP verification | `cd server/fl && pytest` | Pytest suite included in `server/fl/tests` |

*(Detailed Priority Inbox architecture, evaluation, and verification SHA records live in [PRIORITY_INBOX.md](apps/mobile/modules/attune-native/android/PRIORITY_INBOX.md); manual third-party app and OEM checks live in [PRIORITY_INBOX_DEVICE_TESTS.md](apps/mobile/modules/attune-native/android/PRIORITY_INBOX_DEVICE_TESTS.md).)*

---

## Repository Layout

```text
.
├── apps/
│   └── mobile/                       # Expo (React Native) Android app
│       ├── modules/attune-native/    # Local Kotlin Expo module (services, IME, listeners)
│       │   ├── android/PRIORITY_INBOX.md              # Priority Inbox spec, tests & verified SHAs
│       │   ├── android/PRIORITY_INBOX_DEVICE_TESTS.md # Manual third-party & OEM phone checklist
│       │   ├── android/src/main/     # Native Kotlin source, assets, AndroidManifest
│       │   ├── android/src/test/     # Kotlin JVM unit tests (62 classes)
│       │   └── android/src/androidTest/ # Android instrumented tests
│       ├── src/
│       │   ├── app/                  # Expo Router screens (tabs, onboarding, 5 features)
│       │   ├── components/           # Shared editorial UI cards, charts, heroes
│       │   ├── features/             # Feature helpers (e.g., Hinglish heuristic)
│       │   ├── state/                # Native contract bridges, hydration, action hooks
│       │   └── theme/                # Design tokens, color palettes, spacing
│       └── vitest.config.ts          # Vitest suite for native contracts & UI logic
├── models/                           # On-device ONNX notification model & attention evaluation
├── packages/
│   └── design-tokens/                # Shared design tokens (typography, colors, motion)
├── presentation/                     # DTI report LaTeX, diagrams, & design specs (DESIGN_PROMPT.md)
├── scripts/                          # Repo hygiene & test runners (check-no-emoji, test-all, test-priority-inbox)
├── server/
│   └── fl/                           # Federated Learning server (FastAPI + Flower + Docker)
├── AGENTS.md                         # Engineering principles and definition of done
├── CREDITS.md                        # Third-party foundations and license attributions
└── dti-report.pdf                    # Compiled DTI project report
```

---

## Getting Started

### Prerequisites

- **Git LFS**: required for the bundled ONNX notification encoder (`git lfs install && git lfs pull`)
- **Node.js**: `v20.x` or higher
- **Android Studio & SDK**: Android 14+ (API 34/35) with `ANDROID_HOME` configured
- **Java**: JDK 17
- **Python**: `3.11+` (for `server/fl` and model evaluation scripts)

### 1. Mobile App & Native Tests (`apps/mobile`)

```bash
cd apps/mobile
npm install

# Run TypeScript, Vitest, emoji check, and lint
npm run typecheck && npm test && npm run lint

# Verify native module autolinking
npx expo-modules-autolinking resolve --platform android --json modules

# Build and launch on a connected Android device or emulator
npm run android

# Or build a standalone arm64-v8a release APK for physical-device testing
cd android && ./gradlew :app:assembleRelease -PreactNativeArchitectures=arm64-v8a
```

### 2. Unified Test Runners (Repo Root)

```bash
# Run all 5 features (TS + Kotlin JVM + Android instrumented + E2E + FL)
./scripts/test-all.sh

# Run Priority Inbox checks only
./scripts/test-priority-inbox.sh
```

### 3. Federated Learning Server (`server/fl`)

```bash
cd server/fl
python -m venv .venv
source .venv/bin/activate  # Windows: .venv\Scripts\Activate.ps1
pip install -r requirements.txt -r requirements-dev.txt
pytest
uvicorn attune_fl.api:app --host 0.0.0.0 --port 8000 --reload
```

Or with Docker Compose:

```bash
docker-compose up --build
```

---

## Credits & Attributions

Attune builds upon open-source foundations and Android platform APIs. Detailed licensing boundaries and attributions are documented in [CREDITS.md](CREDITS.md).
