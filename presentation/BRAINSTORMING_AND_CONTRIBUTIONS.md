# Brainstorming, Mind Mapping, and Team Contributions

**Project:** Attune ("Same Phone, Just Smarter")  
**Team:** Aman, Prince, Riya, Shreya, Rahul, Yash, Tushar, Rakesh, Omprakash, Varshith

---

## 1. Brainstorming Activities & Idea Generation

### 1.1 Divergent Problem Discovery ("Everyday Phone Frustrations")
In our initial team brainstorming sessions, each pair identified recurring friction points students and commuters experience daily without ever filing a bug report:
- **Group-chat overload:** Urgent exam, viva, and venue updates get buried under memes and chatter once a user mutes a noisy chat.
- **Code-switching typing friction:** Default English keyboards "correct" romanized Hindi (Hinglish) words into unintended English, forcing repeated retyping.
- **Schedule-blind Do Not Disturb:** Fixed DND silences urgent family calls during emergencies yet allows loud alerts during a viva or class.
- **Inaccurate screen-time counters:** Standard screen-time tools count every screen-on second (glances, propped recipes, navigation) as active attention.
- **Environment-blind ringer volume:** Phones blast at full volume in quiet libraries and ring too softly on noisy railway platforms.

### 1.2 Convergent Filtering & Guardrails
To transform five separate ideas into one coherent product, we established strict scope and quality rules:
- **No feature creep:** Build strictly within the five core ideas.
- **Rejected approaches:** No website-only prototype, no hardcoded mock sensor feeds, no cloud-hosted raw text/audio/video inference, and no silent/un-cancellable system overrides.
- **Shared architecture:** Unify all five features under **Sense -> Understand -> Adapt -> Protect -> Care** using shared native Android services and shared design tokens.

### 1.3 Key Engineering Brainstorming Trade-Offs
1. **Screen Time Without Camera Access:** We compared four models: *(A) Front-camera gaze (highest accuracy, medium battery)*, *(B) Motion/interaction sensor fusion (good accuracy, very low battery)*, *(C) Hybrid personal calibration*, and *(D) Usage-duration only*. We implemented **(A)** with on-device face/gaze tracking + optional 5-point personal calibration, paired with **(B)** as an automatic, honestly labelled fallback when camera access is denied.
2. **Notification Uncertainty Safeguard:** Instead of forcing every notification into *Priority* or *Held*, we designed a three-way verdict (*priority*, *held*, or *leave in original app*) and three abstention gates (`confidence >= 0.55`, `margin >= 0.25`, `out-of-distribution similarity >= 0.30`) so ambiguous messages stay untouched in the source app.
3. **Safe, Reversible DND Switching:** We rejected instant DND toggling in favor of a 60-second cancellable warning, monotonic deadline checks, and an encrypted session ownership ledger so Attune never overrides or breaks a user's manual DND.
4. **Private Keyboard Learning:** Rather than uploading typed sentences, we designed on-device encrypted phrase learning plus opt-in Federated Learning that transmits only clipped, differentially private numeric weight updates.

---

## 2. Mind Maps

### 2.1 High-Level Capability Map

![Attune Product and Capability Mind Map](diagrams/attune-mind-map.png)

### 2.2 Cross-Feature Architecture & Fallback Map

![Attune Cross-Feature Architecture and Fallback Flow](diagrams/attune-context-architecture.png)

---

## 3. Individual Team Member Contributions

| Member | Assigned Feature | Key Contributions |
|---|---|---|
| **Aman** | Priority Inbox *(Ranking & NLP)* | Built English/Hinglish message understanding, latest-message-only selection (ignoring stale bundles, group names, and own replies), sender tiers and chat rules, time-decayed learning from opens/replies/dismissals, uncertainty preservation, and the 51-case English/Hinglish ranking evaluation suite. |
| **Prince** | Priority Inbox *(Delivery, Storage & UI)* | Built the real-time notification delivery engine, burst/cooldown handling, lock-screen redaction, hardware-encrypted inbox with 7-day expiry, native Reply/Open/Mark-as-Read actions, the Priority Inbox mobile screen, and the physical-device test plan and automation script. |
| **Riya** | Attune Keyboard *(IME & On-Device Lexicon)* | Co-led the native Android system keyboard service, Hinglish/code-switching token learning, and the in-app keyboard experience. |
| **Shreya** | Attune Keyboard *(Federated Learning & DP)* | Co-led the Federated Learning backend, implementing FedAvg round aggregation, 2-client minimum thresholds, differential-privacy noise validation, containerization, and automated server tests. |
| **Rahul** | Smart Focus *(Context & Timetable Learning)* | Co-led reviewed timetable ingestion (supporting images via OCR, PDFs, spreadsheets, and calendar files), live calendar and foreground-app context sensing, and the on-device gradient-boosting interruptibility model. |
| **Yash** | Smart Focus *(Safe DND & Ledger)* | Co-led the 60-second cancellable Do Not Disturb warning flow, real Android DND policy control, the encrypted session ownership ledger, broadcast recovery, and the Smart Focus mobile screen. |
| **Tushar** | Architecture, Offline ML, UI & Gaze | Led overall system architecture, shared design tokens and editorial mobile UI, offline multilingual notification encoder and calibrated intent classifier, personal gaze calibration, porting of the earlier web gaze math to Android, and cross-feature repository integration. |
| **Rakesh** | True Screen Time *(Accounting & Motion Fallback)* | Implemented consecutive-interval screen-time accounting (daily usage totals, per-app and hourly attribution), motion/posture fallback sensing when camera access is unavailable, and native-to-UI attention data hydration. |
| **Omprakash** | Ambient Volume *(Audio Sensing & Classification)* | Co-led duty-cycled 1-second microphone capture, per-device decibel calibration, acoustic environment classification, and privacy-preserving in-memory audio disposal. |
| **Varshith** | Ambient Volume *(Volume Adaptation & UI)* | Co-led ring and notification volume curves with hysteresis and headphone awareness, per-place learning from manual volume adjustments, and the Ambient Volume mobile screen. |
