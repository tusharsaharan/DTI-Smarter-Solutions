# Camera attention engineering validation

## Guided phone follow-up

- On the updated uncalibrated build, the return-to-center phase yielded 11 attended samples out of 11. Both lateral phases included uncertain readings and some false attended readings. Cue timing and sampling do not establish general accuracy.
- Two guided calibration attempts stopped after the bottom-right target with `position_unstable` and saved no profile. That reason covers several fit limits, so it does not identify the exact failing measurement.
- The follow-up allows a wider bounded range for expression features across screen targets and retains the separate reading and three look-away checks before saving. For a calibrated lateral away estimate, both irises must cross the checked screen envelope and both eyes' expression evidence must agree.

Date: 2026-11-04. Owner: Tushar Saharan. Baseline: `gaze-heuristic-2`.
Current source: `gaze-heuristic-4` with optional personal calibration.

## Implemented boundaries

- Contradictory, missing or invalid evidence withdraws the stable gaze label.
  Two fresh consistent frames are required to establish it again.
- Camera2 capture and image timestamps must match. The realtime sensor clock is
  used only when declared; otherwise request time is a conservative capture bound.
- Evidence expires after two seconds including delivery/inference latency.
  Old, reordered, rotation-changed and stopped-session results cannot renew it.
- A publication gate serializes configuration, inference, rejection, expiry and
  failure with stopping. Android resources remain confined to the camera lock.
- YUV preprocessing validates row/pixel strides, buffer bounds, crop geometry and
  rotations; raw images remain in memory only.
- Protected service dumps expose derived timing, rejection and latency diagnostics.
  Slow rejected inference reports its own latency. Non-inference states clear it.
- The offline evaluator separates incorrect predictions from unknown/uncovered
  duration and never backdates delayed evidence.

## Baseline automated verification

- Full Android native unit suite: **356 passed**, 34 suites, no skips/failures/errors.
- Mobile suite: **75 passed**; lint and TypeScript checks passed.
- Offline evaluator: **23 passed** using Python standard-library unittest.
- Authored-emoji checks passed. These automated tests are not gaze-accuracy data.

Android verification uses JDK 17 and the real native Gradle module. The standalone
ARM64 release variant is minified and signed with the existing development
certificate, matching the installed app and allowing data-preserving updates.

## Baseline physical-device findings

Device model: `24094RAD4I`; Android 16 / API 36.

- Updated APK installed successfully with existing app data retained.
- With camera permission denied, the sensor foreground service ran and the UI
  showed **Attention uncertain** and **Sensor estimate - cannot measure gaze**.
- Camera permission was granted by the participant in Android settings.
- The first gaze trial could not start: release shrinking removed protobuf
  `SystemInfo.platform_`. After the documented protobuf/JNI rules were applied,
  startup reached a second failure: Flogger's stack-based caller lookup.
  The module now includes the version-matched MediaPipe JNI rules, documented
  generated-protobuf retention, and Flogger retention. The rebuilt minified APK
  successfully initialized MediaPipe and processed live camera frames. See `CREDITS.md`.
- Camera capture continued with the app UI backgrounded: accepted-frame counter
  advanced from 542 to 549 in the six-second check.
- After Android reported the screen dozing/locked, camera status was stopped,
  label `UNKNOWN`, and observation/completion/expiry/latency fields were cleared.
  An in-flight frame was rejected as `screen_off_or_locked`. The immediate
  pre-broadcast snapshot was still running; instantaneous screen-off delivery is
  not claimed.
- Unlocking resumed real capture in session 2 with fresh timestamps and a reset
  frame counter. Turning True Screen Time off stopped both attention services.
  The test session was left off; camera permission remains as granted by the user.

### Guided gaze smoke test: accuracy failed

Two 20-second trials were followed by participant confirmation of actual
behavior. The first three seconds of each were excluded as declared before
collection. Normal blinks were allowed. These are self-labelled, single-person
smoke tests, without an independent observer or held-out evaluation split.
Arrival times are conservative device-clock polling times; maximum polling
interval was 284 ms. No accepted-frame counter gaps were observed, but polling
can still miss intervening status changes. No thresholds were tuned to the trials.

| Confirmed behavior | Scored duration | Predicted looking | Predicted away | Unknown |
|---|---:|---:|---:|---:|
| Reading the phone screen | 16.754 s | 0 s | 9.568 s | 7.186 s |
| Looking beside the phone | 16.730 s | 0 s | 4.012 s | 12.718 s |

The uncalibrated classifier failed to recognize screen reading. It must not be
treated as accurate screen-time measurement. Across these observations, known
coverage was 40.6%, and correct duration over all labelled time was 12.0%.
Zero false-looking duration is not evidence of success: it never predicted
looking in either trial. The main false-away reason was `eyes_looking_away`.

Inference latency across the 39 arrivals inside labelled windows: median **131 ms**,
p95 **175.7 ms**. The device declared `sensor_realtime`; processed rotation was
270 degrees. No capture/inference timing rejection or camera runtime error
occurred during either trial. These measurements do not establish power or
sustained thermal behavior.

Derived inputs, the evaluator report, startup-failure logs and feature screenshots
are retained locally in the session's temporary `attune-gaze-device` directory.
No camera frames or landmarks were exported.

Reproducibility hashes:

```text
APK:       05e3194f6c84a4c3f3d8ad19cb9d87ab541241ffe2f6bbd9d966e40ad8e47e31
Input:     6030f79c0fa5143f7a26231f045d16d9da4a8b4e002bc31233c9d2412df6c26b
Evaluator: f71d0e3b46ff1b866ca5126c8b574af141e0cd834de6d0476cd9218fd6e3bdf7
```

## Model provenance and outstanding validation

Bundled and APK-extracted Face Landmarker float16 v1 SHA-256:

```text
64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff
```

Runtime: MediaPipe Tasks Vision `0.10.26`, on-device CPU. No workstation GPU was
available in this environment; no GPU benchmark or training was performed.

Physical verification of personal gaze calibration, a held-out multi-position
and multi-device accuracy evaluation, sustained power/thermal measurement, and
complete camera contention/permission-revocation/lifecycle checks remain
outstanding. Camera-to-sensor hybrid calibration remains planned. Usage accounting,
fallback modelling and per-app/hourly reporting are Rakesh's scope.

Next Tushar task: validate the corrected coordinates and personal calibration
with independently checked positive and negative trials. Preserve this failing
baseline; widening fixed thresholds until this participant passes would not
establish general accuracy.

Integration observations for Rakesh: Usage access remained off, so accounting
was not validated. The UI displayed Full mode despite missing Usage access; an
enabled preference also did not automatically restart services after an APK
replacement/cold launch. These were not changed by the camera work.

## Follow-up accuracy diagnosis and correction

The participant confirmed another continuous reading trial with normal blinks.
An earlier attempt detected no face and is excluded from reading-accuracy claims.
The diagnostic update retained `gaze-heuristic-2`; it only exposed ephemeral,
permission-protected derived ratios.

Across 25 distinct arrivals in the confirmed diagnostic reading capture (including
its initial settling period), iris x medians were -0.068 / 0.074 and the old
aperture-normalized iris y medians were -0.093 / -0.044. The old up-positive
blendshape vertical median was -0.711. Thus strong downward blendshape output
could independently trigger false-away while iris geometry stayed near centre.
Observed reasons: 9 head/eye conflicts, 7 closed/occluded, 6 away, 2 transitions,
and 1 multiple-face result. This diagnoses a failure mechanism; it is not a
held-out accuracy benchmark.

`gaze-heuristic-3` corrects subject-left/right pairing, aligns blend/iris direction
signs, separates vertical iris coordinates from eyelid aperture, and retains
bilateral channel evidence rather than averaging contradictory eyes. A single
channel can no longer force an away label. Personal calibration uses explicit
screen targets followed by separate frozen-profile positive/negative checks.
See `PERSONAL_CALIBRATION.md` for the predeclared protocol and storage contract.

The failing baseline above remains the reference. General accuracy improvement
requires new physical-device observations after calibration; synthetic unit
tests establish boundary behavior, not gaze accuracy.

## Calibration release verification

- Final native suite: **387 passed**, 36 suites, no failures/errors/skips. Includes
  13 calibration-session and 8 personal-profile tests.
- Final minified standalone ARM64 release build succeeded in 6m36s, using JDK 17:
  `:attune-native:testDebugUnitTest :app:assembleRelease -PreactNativeArchitectures=arm64-v8a --offline --max-workers=2`.
- APK Signature Scheme v2 verified with the existing development certificate,
  matching the previously installed app. The package is `app.attune.phone`,
  version `0.1.0` / code `1`, minimum Android API 24 and target API 36.
- APK inspection confirmed the embedded application bundle contains the
  finalization UI, the native code contains `gaze-heuristic-3`, and the bundled
  model hash matches the pinned Face Landmarker artifact above.
- Capture registration and confirmation share the runtime lock. A step cannot
  enter review until any request that could expose within its window is scored
  or rejected. Camera failures and a drain timeout fail the step.
- Regression coverage includes a late unknown changing 8/12 correct observations
  (a provisional pass) into 8/13 (failure), rejection during finalization,
  missing-result timeout, capture-time window boundaries, and a UI heartbeat
  overtaking inference completion. Independent scoped review found no blockers.
- Mobile unit tests: **75 passed**. Lint, TypeScript and authored-emoji checks passed.
- The offline evaluator's **23 tests passed** during this change; its source has
  not changed since that run. No new model training or GPU evaluation occurred.
- The physical phone was disconnected when the calibration build was prepared.
  The participant requested the APK first and phone trials later. This release
  has not yet been installed or physically validated. Guided setup, actual UI
  screenshots, cancellation/shade/background interruption, saved-profile deletion,
  and separate frozen-profile accuracy trials remain pending.

Deliverable: `Attune-gaze-calibration.apk` at the repository root (165,475,715 bytes),
copied from `apps/mobile/android/app/build/outputs/apk/release/app-release.apk`.

```text
APK SHA-256: a37208e0cdd029a607596bd14017d6e8a124019553d01a333b090685f3209171
Certificate: fac61745dc0903786fb9ede62a962b399f7348f0bb6f899b8332667591033b9c
```

When the phone is available: install the signed APK, open True Screen Time,
enable it and camera access, then choose **Personal gaze check → Calibrate my gaze**.
Follow all nine prompts and confirm only steps actually completed. Keep the
resulting profile frozen for fresh reading and off-screen trials; record failures
and unknown duration as well as correct predictions.

## 2026-11-06: gaze uncertainty and phone-position corrections

These are engineering corrections, not new physical-device accuracy results.
The failing positive/negative baseline above remains the reference.

- Large downward facial-expression scores no longer veto consistent, open,
  bilateral iris geometry. That reading route uses lower evidence strength.
  Opposing or perpendicular eye directions, unexplained horizontal/upward scores,
  occlusion, uncertain pose and stale samples still withdraw the gaze label.
  Uncalibrated downward direction cannot be called away solely because the screen
  lies below the camera; it requires a personal screen check.
- Profile storage is versioned by its feature geometry, separately from classifier
  policy. Compatible checked profiles are retained without widening or self-training.
- A fresh camera `UNKNOWN` no longer suppresses available sensor estimates.
  Real camera attention decisions take precedence over posture, including reading
  while holding the phone overhead. Calibration remains unknown attention.
- Sensor windows use bounded time buckets, not a 24-sample cap that prevented
  startup at faster Android delivery rates. Normalized Android gravity, with a
  rate-independent accelerometer fallback, detects face-up/down, upright and
  tilted orientation using angular and dwell hysteresis. Lift/flip contradictions
  withdraw posture rather than retaining face-down. Optional gyro/proximity
  failure cannot keep restarting the accelerometer's observation window.
- The existing one-second service tick recovers missed unlock broadcasts,
  rejected registrations and stalled delivery with bounded retries. Hardware
  availability is separate from successful registration in diagnostics and UI.
- Unchanged proximity readings survive primary motion failures only within their
  current registration session. An initial cached on-change reading starts its
  dwell at receipt, not its old capture timestamp. Gyroscope-dependent motion and
  face-down estimates expire at the gyroscope's original evidence deadline.
  A stopped service's delayed worker failure cannot overwrite replacement status.
- Camera callbacks, the usage recorder and UI snapshots publish the same selected
  source. Incremental UsageEvents caches are shared instead of rescanning history
  for every camera frame. Selection uses immutable, monotonically expiring cached
  evidence without querying usage or waiting for calibration profile I/O inside
  camera publication locks. Calibration activity and revision publish atomically;
  a concurrent begin/cancel invalidates the selected decision. Current timestamped
  OS screen/lock evidence is independent of sensor registration: stale stopped or
  locked state cannot override a fresh unlocked snapshot, and missing screen
  evidence stays unknown. Activity resume is not treated as user interaction.
  Sensor estimates are never reported as measured gaze.
- The existing screen shows phone posture and motion separately from attention.
  Reading deadlines expire in the app as well as native code. Reopening the app
  can restore an enabled sensing preference from the foreground, not secretly
  enable a disabled feature or repeatedly retry on every status update.
- New live events invalidate older in-flight snapshots. Fresh uncertainty cannot
  be replaced by a delayed "looking" snapshot. Legacy attention payloads without
  deadlines are bounded by their original observation time or rejected; receipt
  time never renews a claim.

### Software checks

- Final native unit suite: **469 passed** across 42 suites, no failures, errors or
  skips. Includes high-rate sensor startup, posture transitions, registration and
  on-change recovery, independent gyro expiry, gaze conflicts, and cached evidence
  priority/timing regressions, atomic calibration publication and stopped-sensor
  lock/unlock recovery. Independent recheck confirmed the two final review findings
  resolved; the transient nullable-signature compile error was corrected before
  this passing run.
- Mobile unit tests: **97 passed** across 15 files after the final presentation
  changes. TypeScript, lint and authored-emoji checks passed.
- Minified standalone ARM64 release build succeeded in **1m56s**, using JDK 17,
  offline Gradle and two workers. APK inspection verified zip CRC, native
  `gaze-heuristic-4`/posture markers, phone-position UI strings and the unchanged
  pinned model hash. APK Signature Scheme v2 verifies with the existing development
  certificate; this is a prototype build, not a production signing credential.
- Package: `app.attune.phone`, version `0.1.0` / code `1`, minimum API 24,
  target API 36, ARM64 only. The data-preserving replacement APK is
  `Attune-gaze-posture.apk` (165,500,515 bytes); the older calibration APK remains
  untouched.
- Offline evaluator: **23 tests passed**; its source and the pinned model are
  unchanged. No training or workstation/GPU inference was performed.
- Source-level review of the existing screen confirms shared spacing, type and
  theme tokens, separate attention/posture labels, and explicit uncertainty and
  estimate copy. No connected-device screenshot or visual interaction check was
  possible; this is not a visual/device sign-off.

```text
APK SHA-256: 2ba546e9aec209edd436d7f8a0d8681fe1fb02951833133d4d1b759ea4b62135
Certificate: fac61745dc0903786fb9ede62a962b399f7348f0bb6f899b8332667591033b9c
Model: 64184e229b263107bc2b804c6625db1341ff2bb731874b0bcc2fe6544e0bc9ff
```

### Required physical verification

No phone was connected during the initial investigation. Build and unit-test
results cannot establish correctness on this participant's phone. With an
authorized phone connected, run independently labelled trials for:

1. Natural screen reading, including top/bottom edges, normal blinks and glasses.
2. Eye-only looks left/right/down away from the phone, without changing posture.
3. Flat face-up on a desk, both with reading above it and with nobody reading.
4. Flat face-down, then lift to upright and put down again. Check settling and
   stale-posture withdrawal, not just the final label.
5. Still upright in a stand versus handheld reading. Neither stillness nor
   upright posture alone is ground truth for attention.
6. Overhead reading, screen off/locked, camera denial/contention, no Usage access,
   and missing optional motion/proximity sensors.
7. App UI closed, cold launch/data-preserving APK replacement, and fresh versus
   expired personal-calibration positions.

Report false-looking, false-away, unknown duration and source coverage separately.
Keep camera-only accuracy evaluation separate from the sensor-estimate trials;
do not feed the newly combined UI events into the camera evaluator as gaze truth.
Do not export images, landmarks, typed text or raw sensor streams. The bundled
MediaPipe model and CPU runtime remain unchanged; no GPU training or network
inference is introduced by these fixes.


## November 16 gaze correction and main integration

The reported 72/15 values came from fixed classification constants in both the
uncalibrated classifier and personal profile. Policy `gaze-heuristic-5` computes
continuous heuristic signal strength from the current bilateral eyelid/blink
visibility, distance from the accepted direction boundary and channel agreement.
Unknown direction, including a transition, has zero direction support. This is
not a model probability or independently established accuracy; the existing screen
now labels it signal strength.

Two bounded reading corrections address false uncertainty: tightly central,
individually corroborated horizontal vergence is allowed; a tiny central vertical
iris offset no longer contradicts a downward expression coefficient by itself.
Strong opposed/perpendicular directions, displaced eyes, closed/occluded eyes,
pose uncertainty, missing faces and stale frames still withdraw the gaze claim.
These regressions are synthetic boundary checks, not a new physical benchmark.
MediaPipe's [Face Landmarker documentation](https://developers.google.com/edge/mediapipe/solutions/vision/face_landmarker)
describes its blendshape outputs as expression coefficients; they are not calibrated
screen-relative gaze angles.

A saved profile for another camera position/rotation previously forced every
frame unknown. The runtime now selects fresh uncalibrated evidence for that
position and reports `uncalibrated_camera_position`; the saved checked profile is
retained and selected again when its original camera geometry returns. Collection
still suspends attention decisions, and a checked profile is never applied to a
mismatched position.

No Android device was connected during this follow-up. A new physical reading /
eye-only look-away / rotation trial remains required before claiming improved
accuracy. No compressor, GPU, remote session or remote model was accessed.


### Merged software verification

- Integrated the previously unmerged `Rakesh` attention-accounting commit
  `f1b09ad` with the latest local gaze/sensor changes. GitHub's pull-request API
  listed no pull requests at inspection, so this was a branch merge. Conflict
  resolution retains evidence deadlines, snapshot-generation guards, foreground
  service restoration and immutable source selection. App/hour attribution is
  taken from that same selected evidence, without new camera-path usage queries.
- Pending aggregates coalesce changing confidence by label/source/day/app/hour
  using the lower signal strength. Retry capacity is bounded to 128 aggregates
  and five minutes of observed duration; overflow is explicitly lost and
  disclosed in the existing screen. Successful writes are not retried, deleted
  history invalidates buffered samples, and Gson's new aggregate fields are
  preserved in release builds. Legacy records without those fields are tested
  through read, update and reload.
- Native JUnit: **489 passed**, 44 suites, zero failures/errors/skips. Includes
  six buffer tests, camera-position fallback, variable evidence strength,
  centered-vergence/reading conflict and strong-disagreement regressions.
- Mobile Vitest: **102 passed**, 15 files. TypeScript, Expo lint and the five
  authored-emoji checker tests passed. Offline evaluator: **23 tests passed**.
- Native validation used a checksum-verified portable Temurin 17.0.21+9 and
  local cached Android dependencies; system Java and other chats were unchanged.
- No connected phone/emulator was available. Installation, visual interaction,
  lifecycle behavior and a new physical accuracy benchmark remain unverified.


### Installable release verification

The minified standalone ARM64 release build succeeded using the checked-in optional
`scripts/windows-native-paths.init.gradle`. A direct CMake cache edit was reset by
Gradle; object-path hashing alone also left generated app autolinking targets too
long for Windows. The final init script applies a 250-character object-path limit
and gives only the app a short, workspace-isolated native staging directory at the
checkout drive root. Dependencies and generated Android source were not edited.

Verified the new APK's ZIP CRCs, signing certificate, ARM64 ABI, embedded
`gaze-heuristic-5`, preserved aggregate schema, current Hermes UI strings (including
UTF-16 encoded strings) and unchanged pinned Face Landmarker model. Package:
`app.attune.phone`, version `0.1.0` / code `1`, minimum API 24, target API 36.
The existing development certificate is used; this is a prototype build.

```text
Artifact: Attune-gaze-fixed.apk
Bytes: 165502971
SHA-256: 14a1aa0006dc3ed3cd555c5cf1f6b98573c6a79bcaca8df0f8e5c9beb8d1e64f
Certificate SHA-256: fac61745dc0903786fb9ede62a962b399f7348f0bb6f899b8332667591033b9c
```

ADB still listed no connected devices after packaging. No installation or new
physical gaze-accuracy result is claimed. The local frontend export directory and
ZIP predated this work and are left untracked; they are not app source changes.
