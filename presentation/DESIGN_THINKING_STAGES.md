# Implementation of the Five Design Thinking Stages

**Project:** Attune ("Same Phone, Just Smarter")  
**Team:** Aman, Prince, Riya, Shreya, Rahul, Yash, Tushar, Rakesh, Omprakash, Varshith  
**Platform:** Android (On-Device Mobile App + Native System Services + Optional Federated Learning Server)

---

## Process Overview

![Attune Five Stages of Design Thinking](diagrams/design-thinking-stages.png)

Attune was developed by executing all five Design Thinking stages iteratively. Rather than treating smartphone distractions as disconnected settings, the team unified five ambient-intelligence capabilities into one real, installable Android application around a single loop: **Sense -> Understand -> Adapt -> Protect -> Care**.

---

## Stage 1: Empathize

We started by studying everyday friction on our own phones and observing how college students, commuters, and families cope when their devices fail to read context. People rarely complain about these moments; instead, they adopt quiet workarounds — muting entire group chats, switching to stiff English, missing calls on fixed schedules, ignoring misleading wellness stats, or fumbling with volume buttons.

We synthesized our user research into one overarching archetype (**Suyash**, a student juggling lectures, an internship, and nonstop group chats) and five problem-specific personas:

| # | Persona | Context & Observed Workaround | Core Emotional / Practical Pain |
|---|---|---|---|
| 1 | **Varun** *(First-year student)* | Mutes a 24-member class group flooded with memes and forwards; discovers an urgent exam-hall change only 20 minutes before the paper. | Stops trusting notifications altogether; feels anxious and guilty when critical updates get buried. |
| 2 | **Aryan** *(Bilingual student)* | Texts his mother in Hinglish; the default English keyboard autocorrects code-switched words into unrelated English, forcing constant retyping. | Feels penalized for speaking naturally; wastes effort fighting the keyboard. |
| 3 | **Lakshya** *(Third-year student)* | Relies on clock-based Do Not Disturb; misses three urgent calls from his sister about their grandfather's hospital visit, then gets interrupted by a sale alert during his viva. | Embarrassment in academic settings and guilt over being unreachable during emergencies. |
| 4 | **Vivek** *(Post-exam student)* | Checks screen-time reports and sees 7 hours/day because screen-on glances, a propped-up recipe, and bus navigation are counted as active use. | Feels unwarranted guilt and abandons digital-wellbeing tracking because the numbers feel dishonest. |
| 5 | **Shivam** *(Student & commuter)* | Phone rings at full volume in a silent library, then rings too quietly on a crowded train platform when his mother calls. | Social embarrassment in quiet spaces and missed important calls in noisy environments. |

---

## Stage 2: Define

Cross-analyzing all five personas surfaced a single underlying design gap:

> **Point of View (POV):** Smartphones already possess rich contextual signals — sender identity, typing patterns, calendar and activity state, front-camera gaze, and ambient microphone levels — yet they treat every user, relationship, and environment with static, one-size-fits-all rules.

**How Might We (HMW)** turn the same phone into an adaptive, privacy-respecting companion without adding another complicated productivity system?

From this definition, we locked four non-negotiable design and engineering principles:
1. **One Shared Loop:** Every feature implements **Sense -> Understand -> Adapt -> Protect -> Care**.
2. **Real Signals, Real Actions:** No web-only mockups, invented sensor readings, or demo modes. Every feature reads real Android signals and executes real system actions.
3. **On-Device Privacy by Construction:** Notification text, keystrokes, camera frames, and audio waveforms never leave the phone.
4. **Honest Uncertainty & Graceful Fallbacks:** When a permission is denied or a model is uncertain, the app degrades cleanly without crashing, nagging, or faking precision. Automatic changes must be transparent, cancellable, and reversible.

---

## Stage 3: Ideate

We converged on five focused capabilities — strictly mapped 1:1 to the five personas — and designed how they share context:

| # | Feature | Owners | Sense (Real Signal) | Understand (On-Device Logic) | Adapt (System Action) | Protect / Care (Privacy & Fallback) |
|---|---|---|---|---|---|---|
| 1 | **Priority Inbox** | Aman, Prince | Incoming messaging notifications, sender, and app | English/Hinglish NLP + on-device multilingual semantic model + reply/open history | Holds noise in a quiet digest; re-alerts urgent messages on a Priority channel with Reply, Open, and Mark-as-Read | Hardware-encrypted inbox (7-day expiry); uncertain items remain untouched; zero text leaves device |
| 2 | **Attune Keyboard** | Riya, Shreya | System keyboard keystrokes and language mix | Hinglish lexicon, transliteration, and encrypted on-device phrase learner | Accurate bilingual suggestions without mangling code-switched words | Keystrokes stay on-device; opt-in Federated Learning uploads only clipped, differentially private numeric updates |
| 3 | **Smart Focus** | Rahul, Yash | Reviewed timetable (images, PDFs, spreadsheets, calendars), live calendar, foreground app, charging, headphones | On-device gradient boosting combining timetable priors and manual On/Off/Skip feedback | 60-second cancellable warning before real Do Not Disturb switching, backed by a session ownership ledger | Encrypted local storage; skips automation if DND access or warning channel is unavailable; preserves manual DND |
| 4 | **True Screen Time** | Tushar, Rakesh | App usage events + duty-cycled front camera (2 Hz) & motion sensors | On-device face/gaze tracking + eyelid/head-pose checks + optional 5-point personal calibration | Separates screen time into *attended*, *glance*, and *passive* minutes with weekly Care reports | Camera frames processed in memory and discarded; automatic fallback to labelled motion/interaction estimates when camera is denied |
| 5 | **Ambient Volume** | Omprakash, Varshith | 1-second microphone windows every 20-30 s + headphone state | Calibrated decibel measurement + acoustic environment classification | Dynamically tunes ring and notification volume with hysteresis | Audio buffers discarded after 1 s; only decibel summary and environment label retained; falls back to place/manual profiles |

We also ideated **cross-feature context sharing**:
- Shared device context (calendar, foreground app, charging, and interruptibility) informs Priority Inbox urgency thresholds and Ambient Volume fallbacks.
- Activity and posture signals help True Screen Time classify passive use (such as navigation or propped-up media).

---

## Stage 4: Prototype

We progressed from isolated early experiments — including an initial web-based gaze-tracking prototype — to a unified, installable Android prototype:

1. **Mobile App & Shared Design System**
   - Built with React Native, TypeScript, fluid animations, and custom-drawn gauges and charts.
   - A shared design-token system drives light/dark themes, typography, spacing, and per-feature accents.
   - Includes the **Today**, **Week**, and **You** tabs, dedicated screens for all five features, persona-driven onboarding, and per-feature privacy cards with one-tap data deletion.

2. **Always-On Native Android Services**
   - Implemented in Kotlin and bridged to the mobile UI so notification ranking, the system keyboard, Do Not Disturb scheduling, gaze/motion tracking, and ambient audio classification continue running even when the app UI is closed.

3. **On-Device Machine Learning**
   - **Notification Semantics:** Bundled quantized multilingual sentence encoder and a calibrated 6-class intent classifier gated by confidence, margin, and out-of-distribution thresholds.
   - **Attention & Gaze:** On-device face landmark and iris gaze pipeline paired with optional 5-point personal calibration.

4. **Federated Learning Backend**
   - Containerized Python server executing Federated Averaging (FedAvg) with a 2-client minimum round threshold and differential-privacy verification for Attune Keyboard updates.

---

## Stage 5: Test

We verified the prototype across three layers, separating automated software checks from hardware-dependent validation:

1. **Offline Model & Numerical Parity Evaluation**
   - Evaluated the notification semantic model on CPU (`91.25%` exact agreement including abstentions on synthetic gate calibration; `62.5%` exact agreement / `77.27%` accuracy among accepted predictions on the 32-case frozen benchmark, with abstention and calibration limits documented).
   - Verified numerical parity between Python-exported model weights and on-device Kotlin inference, as well as gaze calibration bounds and fallback behavior.

2. **Automated Codebase, Contract & Unit Test Suites**
   - **Repo Hygiene:** Automated checks enforce zero authored emoji across all source, UI, and documentation files.
   - **Mobile TypeScript & Contracts:** Type-checking, linting, and `113` automated unit/contract tests across `17` test suites covering native bridges, state hydration, notification mapping, focus transactions, attention state, and visual tokens.
   - **Native Android / Kotlin:** `540` JUnit tests across `48` test suites covering tokenization, 51 labelled English/Hinglish ranking cases, encrypted inbox persistence and 7-day expiry, Do Not Disturb ownership/deadline guards, attention interval accounting, ambient volume hysteresis, and keyboard learning.
   - **Federated Learning Server:** Automated Python tests validating FedAvg aggregation, differential-privacy checks, and API security.

3. **Android Emulator & Physical-Device Verification**
   - Built and installed the Android debug app onto an Android 15 emulator to verify the mobile UI, native service binding, and notification listener setup.
   - Prepared structured physical-device acceptance checklists and automated ADB test scripts for real messaging apps (WhatsApp, Telegram, Gmail, SMS), lock-screen privacy, 20-message bursts, process restarts, and OEM battery behavior.
