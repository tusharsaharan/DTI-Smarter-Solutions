# Attune — Complete Project Context & Canva/Figma Master Prompt (Submission Point 5)

> **How to use this file:** Share or upload **only this file (`presentation/DESIGN_PROMPT.md`)** in a fresh ChatGPT conversation (with Canva / design tools enabled). It contains the complete, self-contained project context, exact design tokens, real UI architecture, verified technical facts, team attributions, and exact canvas blueprints needed to generate **Requirement 5: Design and Supporting Files (wireframes, prototypes, design system, and mind maps)**.

---

## PART A — INSTRUCTION PROMPT FOR CHATGPT

```text
You are a Senior Product Designer and Design Systems Architect using Canva (or producing Figma-ready visual specifications).
Read this entire document carefully—it is your single source of truth for our Android Design Thinking & Innovation (DTI) project: **Attune ("Same Phone, Just Smarter")**.

YOUR GOAL
Generate a cohesive, presentation-ready suite of **Design & Supporting Files (Submission Requirement 5)** that complements our existing 11 black-and-white engineering report diagrams (listed in Section 5.3) with:
- **Set 1 (1 Board, 1920x1080):** Visual Design System, Color Tokens, Typography & Component Library
- **Set 2 (2 Boards, 1920x1080):** Low-Fidelity Wireframes, User Flow Architecture & Graceful Degradation Matrix
- **Set 3 (8 Screens, 1080x2400 Portrait 9:16):** High-Fidelity Android App Prototype Mockups
- **Set 4 (2 Boards, 1920x1080):** Divergent Brainstorming (14 -> 5) & 5-Stage Design Thinking Map

STRICT RULES (DO NOT VIOLATE)
1. Aesthetic: Calm, tactile, editorial minimalism (inspired by Nothing OS, Oura, Linear). Generous whitespace, 1px subtle borders, 18px-28px rounded cards, crisp line icons only.
2. Forbidden Elements: ZERO emojis anywhere, ZERO 3D graphics/illustrations, ZERO neon gradients, ZERO glassmorphic blobs.
3. Truthfulness & Honesty: Never invent accuracy percentages, user survey counts, or cloud features. Keep Attune's real wording (e.g., "sensor estimate", "unknown", "left in original app", "manual DND belongs to Android").
4. Exact Palette: Warm stone canvas (#E7E6E2), linen card (#F0EFEB), paper raised card (#FBFAF7), forest ink (#173733), sage accent (#49613C / #A9C58F), terracotta alert (#9C433A), dark button (#23231F with #D8E6C2 label).
5. Execution Strategy: Because 13 designs may exceed one tool-call turn in Canva, generate **Set 1 + Set 2 (Boards 1-3)** first, pause and share links, and wait for my next prompt — OR generate them sequentially without dropping/merging frames. Always include direct editable Canva URLs and clean export filenames.
```

---

## PART B — COMPLETE PROJECT CONTEXT (SINGLE SOURCE OF TRUTH)

### 1. Project Overview & Problem Statement
- **Product Name:** **Attune** (`app.attune.phone`, Android only — no website prototype).
- **Tagline:** *"Same Phone, Just Smarter."*
- **Core Idea:** Smartphones already carry rich sensors and contextual signals (notifications, typing habits, calendar/timetable, activity state, front camera, microphone), yet apply static, one-size-fits-all rules to situations with very different consequences.
- **Unified Product Loop:** Every capability in Attune executes the same 5-step loop:
  `Sense -> Understand -> Adapt -> Protect -> Care`
  1. **Sense:** Read a permitted Android hardware/OS signal with timestamp and source.
  2. **Understand:** Interpret context on-device while explicitly modeling uncertainty.
  3. **Adapt:** Execute a real Android system action only when policy, confidence, and permissions allow.
  4. **Protect:** Keep raw data on-device, safeguard uncertain edge cases, and degrade honestly when permissions are missing.
  5. **Care:** Explain why an action happened, expose limitations, and preserve manual overrides and one-tap deletion.
- **Engineering Discipline:** No mock data, no demo modes, no cloud inference on raw text/audio/video/keystrokes. Persistent services run in Kotlin even when the UI is closed; UI stays crisp in React Native + Expo Router using shared design tokens.

---

### 2. Design Thinking Process, Empathy & Brainstorming

#### 2.1 User Archetype & Five Problem Personas
*(Note: Team-derived design scenarios grounded in everyday college phone friction, not an external population survey.)*

| # | Persona | Setting & Friction | Consequence / Emotional Pain | Attune Design Response |
|---|---|---|---|---|
| 0 | **Suyash** *(Archetype)* | College student juggling lectures, internship work, commuting, and group chats | Quietly muting apps or fighting rigid phone controls | Unifies 5 adaptive capabilities on one handset |
| 1 | **Varun** | Muted 24-member first-year class group; missed exam-hall venue change posted under memes | Anxiety, guilt, constant re-opening of muted chats | **Priority Inbox:** Rank latest message; leave uncertain items in original app |
| 2 | **Aryan** | Texting mother in romanized Hindi (Hinglish); English autocorrect mangles code-switched words | Wastes effort retyping; penalized for speaking naturally | **Attune Keyboard:** Local Hinglish/English suggestions; zero keystroke uploads |
| 3 | **Lakshya** | Clock-based DND silenced sister's urgent hospital call; sale notification rang during viva | Embarrassment in academic settings; fear of missing family emergencies | **Smart Focus:** Timetable + live context + 60s cancellable warning + priority exceptions |
| 4 | **Vivek** | Digital Wellbeing blamed him for 7h screen time from propped recipes, maps, and clock glances | Guilt and distrust of wellness metrics | **True Screen Time:** Separates foreground app time from gaze/motion estimates and `unknown` |
| 5 | **Shivam** | Ringer blasted loudly in silent library, then went unheard on a noisy train platform | Social embarrassment in quiet spaces; missed calls in transit | **Ambient Volume:** Bounded hysteresis ringer adaptation from 1s local mic checks |

#### 2.2 Class-Chat Empathy Synthesis (Say / Think / Do / Feel)
- **Say:** *"How do I mute a noisy class group without missing a sudden room or timing change?"*
- **Think:** *"Checking repeatedly keeps me safe from being late, but breaks my study focus."*
- **Do:** Mute group notifications, skim pinned messages, ask friends for updates.
- **Feel:** Initial relief from muting, followed by lingering anxiety over missing something consequential.

#### 2.3 Brainstorming: 14 Directions Narrowed to 5 Core Capabilities
During divergent ideation, the team explored **14 directions** across phone UX, education, public systems, accessibility, and home life:
- **9 Alternate Directions Explored (not selected for build):**
  1. *Smart Campus* (unified campus discovery & navigation)
  2. *Fairer Education* (broadening skills-based admission pathways)
  3. *Auditable Exam System* (preventing paper leaks & exam irregularities)
  4. *Laws That Work* (making everyday public rules understandable and verifiable)
  5. *Legal Access* (navigating legal documents and matching lawyers)
  6. *Color-Blind Accessibility* (CSS/web visual adaptation across color-vision types)
  7. *Family Attention* (parents' device habits shaping children's attention)
  8. *Convenience Debt* (when removing friction eliminates mindful reconsideration)
  9. *Multi-Generational Home* (supporting belonging across generations in shared homes)
- **Convergence Filter (Why the 5 Phone Ideas Won):** Same college user, same standard Android handset, repeatable daily campus routine, actionable directly via native Android APIs/sensors with strict on-device privacy.

#### 2.4 Iterative Prototype Refinements
- **Notifications:** Shifted from generic sender/chat importance to *newest-message-only* inspection (ignoring stale bundles, group titles, own replies) with strict uncertainty preservation.
- **Gaze Attention:** Initial Android 16 baseline using fixed thresholds classified reading too often as away/unknown (`0.000 s` looking, `9.568 s` away, `7.186 s` unknown). Refined to bilateral eye visibility, eyelid/head pose agreement, 5-point personal calibration, continuous signal strength, and honest `unknown` separation.
- **Smart Focus & Volume:** Replaced instant automation with a visible `60s` cancellable pre-DND warning, UUID session ownership ledger (never overwriting manual DND), min/max volume clamps, and permission-denied fallbacks.

---

### 3. Official Design System & Token Specification (`packages/design-tokens/src/index.ts`)

Use these exact visual constants in every UI screen, wireframe highlight, and design board:

#### 3.1 Colors
- **Canvas Background (`bg`):** `#E7E6E2` (Warm Stone)
- **Card / Surface (`surface`):** `#F0EFEB` (Soft Linen)
- **Raised Card (`surfaceRaised`):** `#FBFAF7` (Warm Paper)
- **Pressed Surface (`surfacePressed`):** `#DFE1D8`
- **Primary Ink (`ink.50` / `text`):** `#173733` (Deep Forest Slate)
- **Dark CTA Fill (`accent`):** `#23231F` with **`onAccent` text:** `#D8E6C2`
- **Secondary Text (`textSecondary`):** `#4F6460`
- **Tertiary Text (`textTertiary`):** `#52645E`
- **Decorative / Muted (`decorative`):** `#7E8F8A`
- **Sage Accent (`sage`):**
  - Accessible on light (`sage.onLight` / `chart.primary`): `#49613C`
  - Deep (`sage.deep` / `chart.secondary`): `#6E8A55`
  - Soft fill (`sage.base`): `#A9C58F` (and `#A9C58F29` tint at ~16% opacity)
- **Danger / Destructive / Alert:** `#9C433A` (Muted Terracotta)
- **Borders:** `border` = `1px solid rgba(23, 55, 51, 0.08)` (`#17373314`); `borderStrong` = `rgba(23, 55, 51, 0.22)` (`#17373338`)

#### 3.2 Typography & Layout Scale
- **Display Font:** `Fahkwang_300Light` (Hero/Story/Display) and `Fahkwang_600SemiBold` (Titles):
  - `hero`: `56px / 64px` (`-1.8` tracking) | `story`: `30px / 39px` | `title1`: `28px / 36px` | `title2`: `22px / 30px` | `indexTitle`: `26px / 34px`
- **UI Body Font:** `Inter_400Regular`, `Inter_500Medium`, `Inter_600SemiBold`:
  - `body`: `16px / 24px` | `callout`: `14px / 20px` | `caption`: `12px / 18px` | `overline`: `11px / 16px`, uppercase, `+1.4` letter spacing
- **Monospace Numerals:** `JetBrainsMono_500Medium` (tabular numerals for stats, dB, scores, countdowns):
  - `statLarge`: `64px / 76px` | `stat`: `40px / 48px` | `statCompact`: `28px / 36px` | `numeral`: `14px / 18px`
- **Spacing & Radius:** `4pt` base grid (`space`: `4, 8, 12, 16, 20, 24, 32, 40, 48, 64, 80`); gutter `24px`; card padding `24px`; `radius`: `xs=8, sm=12, md=18, lg=28, xl=32, pill=999`.
- **Controls:** Touch target min `48px`; button height `56px`; pill tab bar (`Today | Week | You`, width `320px`, height `64px`); `Switch` (`52x32`); circular gauge stroke `8px` (`12px` in `Week`/`Attention` ring).

---

### 4. Deep Feature-by-Feature Engineering & UI Specification

#### Feature 01 — Priority Inbox (Aman & Prince | Persona: Varun)
- **Android Signal:** `NotificationListenerService` captures messaging metadata, sender, app, and conversation updates. Strictly parses the **newest message only** (ignores group titles, older bundled summaries, quoted text, and user's own replies).
- **On-Device NLP & Safeguards:** Pinned multilingual **DistilUSE ONNX** encoder + WordPiece tokenizer + calibrated 6-class college intent head (exams, vivas, classes, deadlines, cancellations, timings, venues in English & Hinglish).
  - **Three Abstention Gates:** `confidence >= 0.55`, top-2 separation `margin >= 0.25`, `out-of-distribution similarity >= 0.30`.
  - **Three-Way Verdict:** `priority` (re-alerted on Priority channel with Reply/Open/Mark read), `digest` ("Held for later" collapsed by app), or `original` ("Left in original app" when uncertain or protected — e.g., calls, alarms, navigation, media, ongoing alerts, or `"Viva cancel nahi hai"` negation / `"Did they move it?"` vague messages).
- **Privacy & Storage:** Hardware-encrypted **Android Keystore AES-GCM** inbox (`7-day` automatic expiry); bounded time-decayed learning from user feedback (`Marked important` / `Marked not important`); zero raw text uploaded.
- **Fallback:** If notification listener or post-notification permission is denied, original Android delivery remains intact without hiding notifications.

#### Feature 02 — Attune Keyboard (Riya & Shreya | Persona: Aryan)
- **Android Signal:** Real system `InputMethodService` (`AttuneInputMethodService`) reading active editor composition, plus an in-app Local Typing Sandbox on the feature screen.
- **On-Device Intelligence:** Incremental prefix/frequency token learner + bilingual Hinglish/English classification and suggestion strip (`[mein | main | me]` style chips) with user-controlled acceptance. FlorisBoard / HeliBoard / AnySoftKeyboard served as architectural references; IndicXlit noted as a planned transliteration seed (not yet bundled).
- **Privacy & Optional Federated Foundation:** Learning pauses automatically in password/sensitive fields and resets transient state on editor exit. Encrypted local snapshot can be wiped anytime. Optional `server/fl` (FastAPI + Flower `FedAvg`) accepts only clipped, Gaussian-noised numeric weight deltas (minimum `2` eligible clients per round; stale versions rejected; zero keystrokes ever leave device).
- **Fallback:** If Attune IME is not enabled in Android input settings, standard system typing continues cleanly; keyboard screen shows honest empty/sandbox state.

#### Feature 03 — Smart Focus (Rahul & Yash | Persona: Lakshya)
- **Android Signal:** User-reviewed timetable (text, `.csv`, `.ics` locally; image/PDF via bundled on-device ML Kit OCR), live calendar, activity state (`Still`, `Walking`, `Transit`), foreground app, charging, and headphone state.
- **On-Device Intelligence & Safe DND Flow:** CPU-only logistic gradient boosting (**24 depth-1 trees**) combining schedule priors, live context, and bounded feedback (`Allow` / `Skip` / manual On/Off) into an interruptibility score (`0-100`).
  - Pre-activation check triggers a **60-second cancellable warning notification** (`Skip this slot`) verified by native posting checks before applying real Android DND (`NotificationManager.setInterruptionFilter`).
  - **Encrypted UUID Ownership Ledger:** Attune records only sessions it starts so expiry/cancellation cleanly restores the prior state. **Manual Android DND is never overwritten** ("This DND state belongs to Android or another app").
  - User exceptions preserved: `Allow priority/starred senders` and `Allow repeat callers`.
- **Fallback:** If `NOTIFICATION_POLICY_ACCESS_SETTINGS` or warning post permission is denied, no silent DND switch runs; screen reports missing permission cleanly.

#### Feature 04 — True Screen Time (Tushar & Rakesh | Persona: Vivek)
- **Android Signal:** `UsageStatsManager` daily/hourly foreground baseline + optional duty-cycled **2 Hz Camera2** front camera + posture/motion sensors (gravity/accelerometer, gyroscope, proximity, interaction events).
- **On-Device Intelligence:** MediaPipe Face Landmarker checks **both eyes/irises, eyelid state, and head direction** across consecutive frames with continuous signal strength and optional **5-point personal calibration** (`Reading` vs `Looking away`).
  - **Honest Attribution:** Outputs distinct buckets — `Attended (Looking)`, `Away / Glance`, and `Unknown` (no-face, closed eyes, transitions, conflicting channels, or stale windows). Camera frames live transiently in RAM and are immediately discarded.
- **Fallback:** When camera permission is denied or unavailable, automatically switches to labelled **Sensor fallback** (explicitly noting *"Sensors cannot measure gaze"*) or **Usage baseline** (*"Android foreground time only; low confidence"*).

#### Feature 05 — Ambient Volume (Omprakash & Varshith | Persona: Shivam)
- **Android Signal:** Duty-cycled **1-second PCM microphone windows every 20-30s** + audio-route / headphone connection state.
- **On-Device Intelligence:** Computes calibrated approximate dB estimate (`30-90 dB` visual scale) + acoustic class (`Quiet room`, `Conversation`, `Street`, `Transit`, `Music`, `Unknown`) and speech-masking confidence check.
  - Applies bounded ringer/notification volume changes via `AudioManager` clamped within user `Min` (e.g. `15%`) and `Max` (e.g. `90%`) sliders, protected by **hysteresis** and **evidence gates** (ignoring sudden short spikes), plus **per-place learning** from manual adjustments.
  - `Leave headphones alone` switch preserves connected headset/Bluetooth routing.
- **Fallback:** 1-second audio buffer discarded immediately in memory; only dB summary and environment class kept. If microphone permission is denied, ordinary manual Android ringer controls remain intact.

---

### 5. System Architecture, Verification Evidence & Existing Report Diagrams

#### 5.1 Repository Modules
- `apps/mobile` — Expo SDK 58 / React Native + Expo Router (`Today`, `Week`, `You`, `Onboarding`, `5 Feature Screens`), Skia gauges/curves, Reanimated transitions, `113` Vitest TypeScript tests (`17` suites).
- `apps/mobile/modules/attune-native` — Persistent Kotlin Android system services (`AttuneNotificationListener`, `AttuneInputMethodService`, Focus engine, Camera/Motion attention, Ambient audio, Keystore encryption), `540` passing Kotlin JUnit tests (`48` suites).
- `packages/design-tokens` — Shared theme palette, typography, spacing, motion specs, feature metadata.
- `models/attention` & `models/notification` — Pinned offline DistilUSE ONNX model provenance, synthetic benchmark, calibration protocol.
- `server/fl` — Optional FastAPI + Flower FedAvg Docker service + Pytest suite.
- `legacy/web` — Earlier Next.js `trueattention` gaze-math source ported into Android Kotlin.

#### 5.2 Honest Verification Summary (Integrated Revision `4ee29bc` / `b5f3ecc`)
- **Automated Software Checks:** **540 Kotlin JUnit tests** across 48 suites (`0` failures); **113 TypeScript/Vitest tests** across 17 suites; strict `tsc --noEmit`; Expo lint; 5 emoji-checker tests across 318+ text files.
- **Android Builds:** Debug APK compiled via Gradle and verified on Android 15 emulator (`attune_api35`) for UI, native module autolinking, and `NotificationListenerService` binding; earlier signed ARM64 package `Attune-gaze-fixed.apk` (Android min API 24, target API 36).
- **Synthetic Notification CPU Benchmark:** Frozen DistilUSE + 6-class head tested on 32 synthetic cases: `20/32` (`62.5%`) exact agreement including abstentions; `22/32` accepted with `17/22` (`77.27%`) correct; `3/4` OOD rejected.
- **Historical Gaze Smoke Baseline (pre-calibration):** Highlighted why simple fixed thresholds failed (`40.6%` known coverage, `12.0%` correct duration, `131 ms` median / `175.7 ms` p95 latency), motivating personal calibration + bilateral eye evidence.
- **Open Validation Scope:** Live physical multi-device campus pilot remains the next step after prototype verification.

#### 5.3 Already Completed Engineering Diagrams (Do NOT Duplicate These 11)
Our LaTeX report (`dti-report.pdf`) already includes 11 black-and-white technical diagrams stored in `presentation/images/`:
1. `From Friction to Android Innovation.png`
2. `Attune_ Five Capabilities Mind Map.png`
3. `Attune System Architecture Fallback Flow.png`
4. `Class-Chat Empathy Map.png`
5. `Priority Inbox Decision Flow.png`
6. `On-Device NLP Pipeline Flowchart.png`
7. `Hinglish Keyboard Workflow Infographic.png`
8. `Smart Focus Session State Flow.png`
9. `True Screen Time Attention Pipeline.png`
10. `Ambient Volume Feedback Control Loop.png`
11. `Privacy-First Local Data Lifecycle.png`

---

### 6. Individual Team Member Contributions (All 10 Members)

| Member | Feature / Area | Concrete Contributions |
|---|---|---|
| **Aman** | Priority Inbox *(NLP & Ranking)* | English/Hinglish ranking, newest-message selection, college context rules, time-decayed feedback learning, uncertainty abstention, 51-case eval suite (Commit `fab2e2d`) |
| **Prince** | Priority Inbox *(Delivery, Storage & UI)* | Real-time delivery/cooldown engine, lock-screen redaction, Keystore AES-GCM 7-day inbox, Reply/Open/Read actions, Inbox UI & device test plan (Commit `2f87c75`) |
| **Riya** | Attune Keyboard *(IME & Learner)* | Co-led native Kotlin `InputMethodService`, Hinglish/code-switching token learner, sensitive-field exclusion, and in-app sandbox |
| **Shreya** | Attune Keyboard *(FL & DP Server)* | Co-led FastAPI + Flower `FedAvg` server, 2-client round threshold, clipping/DP-noise verification, Docker setup, Pytest suite |
| **Rahul** | Smart Focus *(Timetable & Context ML)* | Co-led timetable ingestion (CSV/ICS/OCR), calendar/foreground-app sensing, CPU gradient-boosted interruptibility model |
| **Yash** | Smart Focus *(Safe DND & Ledger)* | Co-led 60s cancellable pre-DND warning, Android `NotificationManager` policy control, encrypted UUID ownership ledger, Smart Focus UI |
| **Tushar** | Architecture, ML, Gaze & Editorial UI | System architecture, `@attune/design-tokens` & editorial RN UI, DistilUSE ONNX integration, personal gaze calibration & uncertainty fixes (Commits `1e50ac3`, `9113079`, `4ee29bc`) |
| **Rakesh** | True Screen Time *(Accounting & Fallback)* | Consecutive-interval foreground accounting (app + hourly history), gravity/accelerometer/proximity fallback, attention hydration (Commit `f1b09ad`) |
| **Omprakash** | Ambient Volume *(Audio Sensing)* | Co-led duty-cycled 1s microphone capture, calibrated dB estimation, acoustic environment classification, immediate RAM buffer disposal |
| **Varshith** | Ambient Volume *(Control & UI)* | Co-led bounded ringer/notify hysteresis curves, headphone route checks, per-place manual learning, Ambient Volume screen |

---

## PART C — EXACT BLUEPRINTS TO GENERATE IN CANVA (13 ARTBOARDS)

### SET 1 — Visual Design System & Token Sheet (`1920x1080`, 16:9 Landscape)

#### Board 1: `01_Design_System_Token_Sheet`
4 clean vertical columns on `#E7E6E2` Warm Stone canvas:
- **Header:** Eyebrow `DESIGN SYSTEM v1.0 | @ATTUNE/DESIGN-TOKENS` | Title `Attune Editorial Design System` | Right badge `React Native + Kotlin IME`
- **Column 1 (Color Architecture):** Large swatches with exact hex codes: `#E7E6E2 Canvas`, `#F0EFEB Surface`, `#FBFAF7 Raised`, `#173733 Primary Ink`, `#49613C Sage Primary`, `#A9C58F Sage Tint`, `#9C433A Alert Terracotta`, `#23231F CTA Dark (#D8E6C2 Text)`.
- **Column 2 (Typography & Tabular Grid):** Show actual scale specimens: `Fahkwang Light 56px` ("Same phone, just smarter."), `Inter Medium 16px` + tracked uppercase `Overline 11px`, `JetBrains Mono 40px` tabular numerals (`540`, `1h 52m`, `42 dB`).
- **Column 3 (UI Component Kit):** Wireframe/rendered examples of `Rounded Card (28px, 1px hairline border)`, `Sage Switch`, `Uncertainty Chip ("Left in original app")`, `Circular Attention Ring Gauge`, `Standardized PrivacyCard (Senses | Stored | Delete)`, and `Floating Pill TabBar (Today | Week | You)`.
- **Column 4 (Accessibility & Anti-Clutter Rules):** `48dp min touch targets`, `4pt spacing grid`, `Reduce Motion compliance`, `Strict Zero-Emoji & Zero-3D Policy`.

---

### SET 2 — Low-Fidelity Wireframes & User Flows (`2 x 1920x1080`, 16:9 Landscape)

*(Visual style: Crisp monochrome architectural wireframe blueprint on `#FBFAF7` paper grid, `#173733` 1.5px outlines, sage `#49613C` dashed flow connectors, numbered callout badges `01`-`05`.)*

#### Board 2: `02_Wireframe_Onboarding_and_Degradation_Flow`
Horizontal 5-screen user journey wireframe with branching fallback arrows:
1. **W1 — Welcome & Loop:** Figure-eight track -> 5 loop steps -> `Skip` / `Continue` buttons.
2. **W2 — Persona Stories (x5):** Swipeable card pairing student problem (Varun..Shivam) with single-sentence Attune response.
3. **W3 — Permission Transparency (1 of 11):** Step bar, plain-language reason, `"Powers [Features]"` pills, `Allow` vs `Not now`. Branch arrow down from `Not now`: *"Degrades cleanly to Baseline / Fallback mode — never crashes or nags"*.
4. **W4 — Today Hub:** `Last Context Read` folio card (`Why this estimate?`) + numbered `01-05` editorial index + bottom 3-tab pill (`Today | Week | You`).
5. **W5 — Week & You Control:** Weekly perspective summary + Permission audit list + One-tap `Delete all data` confirmation flow (`Manual DND stays untouched`).

#### Board 3: `03_Wireframe_Feature_Screen_Blueprints`
Side-by-side low-fidelity structural skeletons of all 5 feature screens inside `Apps/Mobile`:
- **Wireframe 01 (Priority Inbox):** Hero toggle -> `Priority Now` action card (`Reply / Open / Mark read`) -> `Held for later` collapsed app groups -> `Left in original app` abstention box -> `Keystore 7-day PrivacyCard`.
- **Wireframe 02 (Attune Keyboard):** Weekly saved keystrokes card -> Stacked `Language Mix` bar -> `Local Typing Sandbox` input + Hinglish suggestion chips -> `Opt-in DP Federated Learning` card.
- **Wireframe 03 (Smart Focus):** Interruptibility score -> Active `60s Warning Banner (Skip)` -> `Manual DND Ownership` notice -> Starred/Repeat caller toggles -> Session event log.
- **Wireframe 04 (True Screen Time):** Dual comparison ring (`Android Foreground` vs `Attention Estimate`) -> Honest `Source` selector badge (`2 Hz Gaze` / `Sensor Fallback` / `Usage Baseline`) -> 24h bar chart -> 5-pt calibration button.
- **Wireframe 05 (Ambient Volume):** Large `dB` readout + Room chip -> `Min-Max` ringer curve bounds -> `Leave headphones alone` switch -> `1s Audio Disposal` note.

---

### SET 3 — High-Fidelity Android Prototype Screens (`8 x 1080x2400`, 9:16 Portrait)

*(All 8 screens use exact `#E7E6E2` / `#F0EFEB` / `#FBFAF7` / `#173733` / `#49613C` tokens, clean Android status bar `9:45`, bottom gesture indicator, crisp line icons, zero emojis.)*

1. **Screen 1 (`04_Screen_01_Onboarding_Loop`):**
   - Eyebrow `ATTUNE` + minimal continuous figure-eight vector curve.
   - Headline: `Same phone, just smarter.`
   - Stacked list `01 Sense · 02 Understand · 03 Adapt · 04 Protect · 05 Care`.
   - Raised persona card (`#FBFAF7`): *"Varun missed the exam-hall change. It sat in a muted group chat."*
   - Pagination dots + Bottom bar: `Skip` (left) | `Continue ->` dark `#23231F` pill button (right).

2. **Screen 2 (`05_Screen_02_Permissions_Setup`):**
   - Back circle button + 11-segment progress bar (step 1 active).
   - Overline: `1 OF 11` | Display Title: `Notification access`
   - Copy: *"So Attune can read incoming messages on this phone and rank them. Nothing leaves the device."*
   - Raised card `POWERS`: `[Inbox]` `[Focus]` chips.
   - Bottom CTAs: Full-width dark pill `Allow` + Ghost button `Not now` + honest note: *"Anything skipped stays off."*

3. **Screen 3 (`06_Screen_03_Today_Context_Hub`):**
   - Eyebrow `FRIDAY, 5 DECEMBER` | Greeting `Good afternoon`
   - Context Folio Card (`#F0EFEB`): Header `LAST CONTEXT READ` / `5 Dec · 14:10` -> Headline `Classroom block · Still · Wi-Fi` -> Stat `Estimate at that read: 18 / 100` -> Caption *"This saved estimate is not live status or your DND setting."* -> `Why this estimate` + `Open Smart Focus ->`
   - Section `ON THIS PHONE / Five ways to adapt.` with rows `01 Priority Inbox` through `05 Ambient Volume` and sage active indicators.
   - Floating bottom tab pill: `Today` (selected) | `Week` | `You`.

4. **Screen 4 (`07_Screen_04_Priority_Inbox`):**
   - Header: `01 · VARUN` / `Priority Inbox`
   - `PRIORITY NOW` Card (`#FBFAF7`): `WhatsApp · CSE-A Official · 2m ago` -> `"Exam hall changed to B-204, reporting 9:45 sharp."` -> Sage chip `Schedule & venue change` -> Buttons `[Reply] [Open] [Mark read]`.
   - `HELD FOR LATER`: `WhatsApp · 12 held` (collapsed) + `Telegram · 4 held`.
   - `LEFT IN ORIGINAL APP`: *"1 message left in place — Confidence below gate; Attune did not move it."*
   - Footer `PrivacyCard`: Keystore AES-GCM (7-day expiry) · Zero uploads + `Delete inbox data`.

5. **Screen 5 (`08_Screen_05_Attune_Keyboard`):**
   - Header: `02 · ARYAN` / `Attune Keyboard`
   - `THIS WEEK` Stat Card: Monospace `312` `keystrokes saved` | `142 Corrections avoided` | `48 Words learned`.
   - `LANGUAGE MIX`: 3-segment proportional horizontal bar (`English 52% | Hinglish 41% | Other 7%`).
   - `LOCAL TYPING SANDBOX` Card (`#FBFAF7`): Input `"Kal ki class B-204 mein hai"` -> Suggestion chips `[mein]` `[main]` `[me]` -> Label `Sensitive fields excluded`.
   - `FEDERATED LEARNING` Card: `"Clipped, DP-noised numeric deltas only (opt-in)"` with OFF switch.

6. **Screen 6 (`09_Screen_06_Smart_Focus`):**
   - Header: `03 · LAKSHYA` / `Smart Focus`
   - `PRE-DND WARNING` Card (`#FBFAF7`, `#9C433A` hairline accent): `Smart Focus starts in 48s` | `DBMS Lecture · 2:00 - 3:00 PM` | Buttons `[Skip this slot]` + `[Start now]`.
   - `EXCEPTIONS & OWNERSHIP` Card: `Allow priority/starred senders (ON)` | `Allow repeat callers (ON)` | Note: *"Manual Android DND is never overwritten. Tracked by encrypted session ledger."*
   - `RECENT LOG`: `14:00 Let through (Family call)` | `12:30 Do Not Disturb off`.

7. **Screen 7 (`10_Screen_07_True_Screen_Time`):**
   - Header: `04 · VIVEK` / `True Screen Time`
   - Comparison Ring Card (`#F0EFEB`): Circular ring gauge (`3h 10m` outer track vs `1h 52m` sage arc) + Side stats: `ANDROID SAYS 3h 10m` | `ATTENTION ESTIMATE 1h 52m`.
   - `SOURCE & HONESTY` Card (`#FBFAF7`): Badge `2 Hz On-Device Gaze` + Breakdown: `1h 52m Attended | 44m Away | 34m Unknown (unclassified)`. Explicit caption: *"Motion fallback cannot measure gaze."*
   - 24-hour vertical bar chart + note: *"Camera frames discarded immediately in RAM."*

8. **Screen 8 (`11_Screen_08_Ambient_Volume_and_Care`):**
   - Header: `05 · SHIVAM & WEEKLY CARE` / `Ambient Volume & Care`
   - Top Card (`#FBFAF7`) **Ambient Volume**: Hero monospace `42 dB` + `Quiet room` chip + `88% evidence confidence` -> Ringer target `28%` within `[Min 15% - Max 90%]` bounds -> `Leave headphones alone (ON)` -> *"1s audio discarded immediately."*
   - Bottom Card (`#F0EFEB`) **Week Care & Control**: `38 held` | `142 typos avoided` | `1h 52m attended` | `11 volume shifts` -> Terracotta action link `Delete all data on this phone`.

---

### SET 4 — Brainstorming & Design Thinking Boards (`2 x 1920x1080`, 16:9 Landscape)

#### Board 4: `12_Brainstorming_14_to_5_Matrix`
- Title: `Divergent Exploration (14 Directions) -> Convergent Android Scope (5 Capabilities)`
- Left Grid (9 muted `#F0EFEB` cards): `Smart Campus`, `Fairer Education`, `Auditable Exam System`, `Laws That Work`, `Legal Access`, `Color-Blind Accessibility`, `Family Attention`, `Convenience Debt`, `Multi-Generational Home`.
- Center Filter Bar (`#23231F` / `#D8E6C2`): `Criteria: Single College User · Real Android Signals & Actions · Strict On-Device Privacy · Daily Loop`
- Right Grid (5 sage-accented `#FBFAF7` cards with owner tags): `01 Priority Inbox (Aman & Prince)`, `02 Attune Keyboard (Riya & Shreya)`, `03 Smart Focus (Rahul & Yash)`, `04 True Screen Time (Tushar & Rakesh)`, `05 Ambient Volume (Omprakash & Varshith)`.

#### Board 5: `13_Five_Design_Thinking_Stages_and_Team`
- Horizontal 5-stage editorial map with feedback loop arrow from `5. Test` back to `1. Empathize` & `2. Define`:
  1. `Empathize` (Suyash + Varun, Aryan, Lakshya, Vivek, Shivam)
  2. `Define` (Static rules vs shifting context; `Sense -> Understand -> Adapt -> Protect -> Care`)
  3. `Ideate` (14 -> 5 selection + honest permission fallbacks + abstention gates)
  4. `Prototype` (RN Design Tokens + Kotlin OS services + DistilUSE ONNX / Gaze / Audio + Optional FL server)
  5. `Test` (`540` Kotlin JUnit tests, `113` TS/Vitest tests, Android 15 emulator APK, synthetic NLP benchmark & physical gaze baseline refinement)
- Bottom Strip: Concise 10-member ownership ribbon naming all 10 team members accurately.

---

## PART D — MULTI-TURN HANDOFF COMMANDS FOR CHATGPT

If ChatGPT finishes Set 1 & Set 2 first, send these exact short follow-ups in the same chat:
1. `"Great — now generate Set 3 (Screens 1 to 4: Onboarding, Permissions, Today Hub, Priority Inbox) at 1080x2400 using the exact tokens from 5.md."`
2. `"Now generate Set 3 (Screens 5 to 8: Attune Keyboard, Smart Focus, True Screen Time, Ambient Volume & Care) at 1080x2400."`
3. `"Now generate Set 4 (Boards 4 and 5: Brainstorming 14->5 Matrix and Design Thinking Stages) at 1920x1080, plus a summary table of all 13 editable Canva links and PNG/PDF export filenames for Submission Folder Point 5."`
