# Priority Inbox: device test plan

What the JVM tests already cover (`src/test/.../notification`): ranking on 51 labelled English/Hinglish
messages (recall, false suppression, false alerts, uncertainty), latest-message selection, own-reply
detection, learning (idempotent taps, decay, overrides), the encrypted inbox (restart survival, no
plaintext on disk, wrong key/corrupt file, deletion, 7-day expiry), burst/cooldown, duplicate re-posts,
and notification removal handling. Initially bundled, ambiguous or secret notifications stay in the source app.

What only a real phone can prove is below. Run it on at least one Android 13+ phone and one Android
10–12 phone, plus one aggressive OEM (Xiaomi/Oppo/Vivo/Samsung) if available. Record results in the
table at the end; a failure is a bug report, not a footnote.

Setup: install a dev build, enable Priority Inbox, grant notification access, allow notifications (Android 13+ dialog), and
in WhatsApp/Telegram **mute the test groups** (Attune becomes their sound). Use a second phone to send.

## 1. Real messaging apps

| # | App | Send from the second phone | Expect |
|---|---|---|---|
| 1.1 | WhatsApp group | "Tomorrow’s exam hall changed to B-204" | Attune "Priority messages" heads-up alert; WhatsApp's own notification gone; schedule change reason |
| 1.2 | WhatsApp group | "lol" following an unread exam update | Source bundle stays visible; the earlier exam does not force a new priority alert |
| 1.3 | WhatsApp 1:1 | "kal ki class nahi hogi" | Priority alert |
| 1.4 | WhatsApp | Reply from the Attune alert's **Reply** button | Reply arrives on the second phone; Attune alert disappears; Attune shows "Replied" |
| 1.5 | WhatsApp | Tap the Attune alert | Opens that exact chat; message shows "Opened" |
| 1.6 | WhatsApp | **Mark as read** on the Attune alert | Chat marked read in WhatsApp (blue ticks on sender); alert gone |
| 1.7 | WhatsApp | Read the held message on WhatsApp Web, then send one more message | Only an explicit source removal or reply may change the old entry state |
| 1.8 | Telegram group | "Lecture preponed to 9 am" | Priority alert; Reply works |
| 1.9 | Gmail | Body "Last date to register is today" | Priority alert; tap opens the email |
| 1.10 | SMS (Google Messages) | "Your OTP is 4821" | Left in place (not held, not alerted twice) |
| 1.11 | Instagram | Like a post | Held |
| 1.12 | Any | Incoming call, alarm, Maps navigation, music | Never touched |

## 2. Lock screen

| # | Step | Expect |
|---|---|---|
| 2.1 | Secure lock (PIN), "Show sensitive content only when unlocked" | Attune alert shows "Priority message · From WhatsApp", no text |
| 2.2 | Same, held summary | Shows "N notifications held for later", no lines |
| 2.3 | Unlock | Full text and actions appear |
| 2.4 | Source app marks a chat secret (e.g. Signal) | Original notice stays in the source app |

`scripts/notify-device-test.sh lockscreen` drives the posting/locking part.

## 3. Bursts

| # | Step | Expect |
|---|---|---|
| 3.1 | `scripts/notify-device-test.sh burst` (20 messages in ~5 s) | Exactly one audible alert; later priority updates silent (quiet channel) for 60 s; no duplicate Attune alerts; app stays responsive |
| 3.2 | 30 messages to a muted WhatsApp group in 1 min | One summary, count increases, no sound |
| 3.3 | Important message followed by memes in the same chat | Important alert stays visible; memes held separately |

## 4. Updates, dismissals, reconnects

| # | Step | Expect |
|---|---|---|
| 4.1 | Swipe away an Attune alert, then the app re-posts the same chat unchanged | Not shown again; Attune lists it as "Dismissed" |
| 4.2 | `scripts/notify-device-test.sh rebind` | Messages posted while disconnected are ranked once, silently |
| 4.3 | Reboot the phone | Listener reconnects; held/priority messages still in Attune; summary restored |

## 5. Process recovery

| # | Step | Expect |
|---|---|---|
| 5.1 | `scripts/notify-device-test.sh restart` | Listener re-bound; held text still readable in Attune |
| 5.2 | After 5.1, press Reply on an older Attune alert | Notification changes to "Couldn't send from here. Tap to reply in WhatsApp." (honest fallback) |
| 5.3 | After 5.1, tap Open in Attune on an older message | Opens WhatsApp (chat link gone after restart); Attune says so |
| 5.4 | Enable battery optimisation for Attune, leave idle 1 h (OEM phone) | Record whether the listener survived; the health card should say so if not |

## 6. Permissions and channels

| # | Step | Expect |
|---|---|---|
| 6.1 | Deny the Android 13 notification dialog twice | "Fix in settings" opens Attune's notification settings |
| 6.2 | Block the "Priority messages" channel | Health card warns; important messages are left in their app (never lost) |
| 6.3 | Block "Held for later" | Health card warns; held messages still listed in Attune |
| 6.4 | Revoke notification access | Health card + feature hero explain it; nothing is faked |

## 7. Deletion

| # | Step | Expect |
|---|---|---|
| 7.1 | Delete one message in Attune | Gone from Attune; its Attune alert removed |
| 7.2 | "Delete all notification data" | Inbox, records, tags, rules and learning cleared; Attune alerts removed |
| 7.3 | `adb shell run-as app.attune.phone ls no_backup` after 7.2 | No `attune_notification_*` files |

## Results

| Test | Phone / Android | Pass? | Notes |
|---|---|---|---|
| | | | |
