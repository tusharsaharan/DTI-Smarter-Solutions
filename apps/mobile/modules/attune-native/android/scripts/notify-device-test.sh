#!/usr/bin/env bash
# Priority Inbox device checks that can be driven over adb (Android 10+, USB debugging on).
# Real messaging-app checks (WhatsApp, Telegram, Gmail, SMS, Instagram) are manual: see
# ../PRIORITY_INBOX_DEVICE_TESTS.md. Shell-posted notifications come from com.android.shell,
# which Attune ranks like any other app.
#
# Usage: ./notify-device-test.sh <burst|restart|rebind|lockscreen|state|all>
set -euo pipefail

APP="app.attune.phone"
LISTENER="$APP/app.attune.attunenative.notification.AttuneNotificationListenerService"

sh_quote() {
  printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"
}

post() { # post <tag> <conversation> <who> <text>
  local q_tag q_conv q_msg q_text
  q_tag=$(sh_quote "$1")
  q_conv=$(sh_quote "$2")
  q_msg=$(sh_quote "$3:$4")
  q_text=$(sh_quote "$4")
  adb shell "cmd notification post -S messaging --conversation $q_conv --message $q_msg $q_tag $q_text" >/dev/null
}

state() {
  echo "── Attune notifications currently shown ──"
  adb shell dumpsys notification | grep -E "NotificationRecord.*pkg=$APP" || echo "(none)"
  echo "── Listener binding ──"
  adb shell dumpsys notification | awk '
    /Live notification listeners|Enabled listeners/ { in_section=1; next }
    in_section && /^[[:space:]]*$/ { in_section=0 }
    in_section && /^[^[:space:]]/ && !/^[[:space:]]/ { in_section=0 }
    in_section { print }
  ' | grep -i "$APP" || echo "Attune listener NOT bound"
}

burst() {
  echo "Posting 20 messages in ~5 s to one chat: 1 important, the rest chatter."
  post burst "CSE-A test" "Rohit" "lol"
  for i in $(seq 1 9); do post burst "CSE-A test" "Rohit" "haha $i"; done
  post burst "CSE-A test" "Prof" "Exam hall changed to B-204, reporting 9:45"
  for i in $(seq 1 9); do post burst "CSE-A test" "Rohit" "meme $i"; done
  sleep 3
  echo "Expect: no stale cancellation or duplicate Attune alerts as the source is updated."
  state
}

restart() {
  echo "Posting a message to hold, then crashing the app process."
  post restart "Promo test" "Shop" "FLAT 60% OFF ends tonight, use code SALE"
  sleep 2
  adb shell am crash "$APP" >/dev/null 2>&1 || adb shell am kill "$APP" >/dev/null 2>&1 || true
  sleep 5
  echo "Expect: the listener is re-bound by Android, the held message is still in the summary, and"
  echo "        opening Attune > Priority Inbox still shows its text (encrypted inbox survived)."
  state
}

rebind() {
  echo "Revoking and re-granting notification access."
  adb shell cmd notification disallow_listener "$LISTENER"
  sleep 2
  post rebind "Offline test" "Didi" "call me urgently"
  adb shell cmd notification allow_listener "$LISTENER"
  sleep 5
  echo "Expect: reconnect preserves the already visible source message and removes stale Attune alerts."
  state
}

lockscreen() {
  echo "Posting an important message, then locking the screen."
  post lock "Didi" "Didi" "Urgent: call me now"
  sleep 2
  adb shell input keyevent KEYCODE_SLEEP
  sleep 1
  adb shell input keyevent KEYCODE_WAKEUP
  echo "Expect (secure lock screen): 'Priority message · From Shell' with NO message text until unlocked;"
  echo "        the held-for-later summary shows only a count. Check visually, then unlock."
}

case "${1:-all}" in
  burst) burst ;;
  restart) restart ;;
  rebind) rebind ;;
  lockscreen) lockscreen ;;
  state) state ;;
  all) burst; restart; rebind; lockscreen ;;
  *) echo "usage: $0 <burst|restart|rebind|lockscreen|state|all>"; exit 1 ;;
esac
