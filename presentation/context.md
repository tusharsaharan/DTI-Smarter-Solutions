# Design Context Brief for Canva (Point 5: Design & Supporting Files)

Use this context to generate wireframes, mobile UI mockups, mind maps, and supporting design visuals for **Attune** in Canva.

---

## 1. Brand & Visual Identity

- **Product Name:** Attune
- **Tagline:** "Same Phone, Just Smarter"
- **Core Loop:** Sense -> Understand -> Adapt -> Protect -> Care
- **Visual Style:** Calm, editorial, quietly confident, generous whitespace, clean cards, crisp rounded corners, no clutter, no 3D decoration, and no emojis (use clean line icons only).
- **Color Palette:**
  - **Canvas Background:** `#FBFAF7` (warm off-white)
  - **Card Surface:** `#F2F1EC` / `#E7E6E2`
  - **Primary Text / Ink:** `#173733` (deep forest green-slate)
  - **Secondary Text:** `#4F6460`
  - **Primary Accent (Sage):** `#A9C58F` (soft) / `#49613C` (deep)
  - **Alert / Warning:** `#9C433A`
- **Typography:** Clean modern sans-serif (e.g., Inter / Inter Tight) for headings and body; monospace numerals for live stats, percentages, and timers.

---

## 2. Product Overview

**Problem:** Smartphones already have rich signals (notification senders, typing patterns, calendar/activity state, front-camera gaze, and ambient microphone levels), but they treat every person and moment with fixed, one-size-fits-all rules.

**Solution:** An on-device Android companion that adapts quietly in the background without uploading raw messages, keystrokes, camera frames, or audio.

**Team (10 Members):** Aman, Prince, Riya, Shreya, Rahul, Yash, Tushar, Rakesh, Omprakash, Varshith.

---

## 3. The 5 Core Features & User Personas

1. **Priority Inbox** *(Aman, Prince — Persona: Varun, student missing exam updates in muted chats)*
   - **What it does:** Ranks incoming messages on-device using English/Hinglish understanding and reply history. Holds low-value noise in a quiet digest and re-alerts urgent messages (exams, deadlines, venue changes, cancellations) with Reply, Open, and Mark-as-Read actions. Uncertain messages stay untouched in the original app.
2. **Attune Keyboard** *(Riya, Shreya — Persona: Aryan, bilingual student texting in Hinglish)*
   - **What it does:** A system keyboard that learns Hinglish and code-switching patterns on-device so words are not mangled by English autocorrect. Supports opt-in, differentially private Federated Learning (no raw text uploaded).
3. **Smart Focus** *(Rahul, Yash — Persona: Lakshya, missing urgent family calls on fixed DND)*
   - **What it does:** Learns from a user-reviewed timetable and live phone context, then shows a 60-second cancellable warning before switching real Do Not Disturb. Never overrides manual DND.
4. **True Screen Time** *(Tushar, Rakesh — Persona: Vivek, feeling guilty over inaccurate screen-time totals)*
   - **What it does:** Separates active *Attended* screen time from brief *Glances* and *Passive* use (propped-up media or navigation) using duty-cycled front-camera gaze (with an automatic, honestly labelled motion-sensor fallback when camera access is denied).
5. **Ambient Volume** *(Omprakash, Varshith — Persona: Shivam, phone ringing loudly in a library / quietly on a train)*
   - **What it does:** Samples 1-second ambient sound windows to adjust ring and notification volume smoothly between quiet and loud environments while discarding raw audio immediately.

---

## 4. Requested Canva Deliverables (Point 5)

Please generate clean, exportable Canva designs matching the `#FBFAF7` / `#173733` / `#A9C58F` palette:

1. **Mobile App Wireframes & High-Fidelity Screen Mockups (Android Portrait 9:16):**
   - **Screen 1 — Onboarding:** "Same phone, just a bit smarter" + 5-step loop (Sense, Understand, Adapt, Protect, Care).
   - **Screen 2 — Today Dashboard:** Live context status card + 5 clean feature tiles showing real-time state.
   - **Screen 3 — Priority Inbox:** Toggle, health status card, *Priority now* message card (with Reply / Open / Mark Read), *Held for later* grouped summary, and Privacy card.
   - **Screen 4 — Smart Focus:** Reviewed timetable summary, 60-second cancellable DND warning banner, and manual override controls.
   - **Screen 5 — True Screen Time & Ambient Volume:** Attended vs. Glance vs. Passive breakdown ring/bar + Ambient decibel & environment profile card.
   - **Screen 6 — Weekly Care Report:** Calm, guilt-free weekly summary of interruptions prevented, keystrokes saved, and real attention time.
2. **Visual Mind Map (Landscape 16:9):**
   - Central node **Attune** branching into the 5 features, each showing **Signal -> Intelligence -> Action -> Privacy**.
3. **5-Stage Design Thinking Infographic (Landscape 16:9):**
   - **1. Empathize** (6 Personas) -> **2. Define** (Root Cause & Principles) -> **3. Ideate** (5 Features & Fallbacks) -> **4. Prototype** (Android + On-Device AI) -> **5. Test** (Model Evals, Unit Tests & Device Checks).
