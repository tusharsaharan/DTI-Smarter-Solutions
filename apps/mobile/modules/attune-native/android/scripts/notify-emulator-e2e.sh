#!/usr/bin/env bash
# Automated Android emulator / device E2E test suite for Priority Inbox.
# Requires `app.attune.phone` installed, notification listener allowed, and Priority Inbox enabled.
set -euo pipefail

APP="app.attune.phone"
LISTENER="$APP/app.attune.attunenative.notification.AttuneNotificationListenerService"
PASS=0
FAIL=0
DUMP_FILE=$(mktemp)
cleanup() {
  rm -f "$DUMP_FILE"
  adb shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
  adb shell am set-standby-bucket "$APP" active >/dev/null 2>&1 || true
}
trap cleanup EXIT

pass() { echo "[PASS] $1"; PASS=$((PASS + 1)); }
fail() { echo "[FAIL] $1"; FAIL=$((FAIL + 1)); }

post_msg() {
  local tag="$1" conv="$2" sender="$3" text="$4"
  adb shell "cmd notification post -S messaging --conversation '$conv' --message '$sender:$text' '$tag' '$text'" >/dev/null
}

refresh_dump() {
  adb shell dumpsys notification > "$DUMP_FILE"
}

ensure_setup() {
  adb shell cmd notification allow_listener "$LISTENER" >/dev/null
  adb shell pm grant "$APP" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  adb shell appops set "$APP" GET_USAGE_STATS allow 2>/dev/null || true
  adb shell cmd notification allow_dnd "$APP" 2>/dev/null || true
  sleep 2
  refresh_dump
  if grep -A15 "Live notification listeners" "$DUMP_FILE" | grep -qi "$APP"; then
    pass "AttuneNotificationListenerService is bound"
  else
    fail "AttuneNotificationListenerService is NOT bound"
  fi
}

test_priority_fallback_without_content_intent() {
  # Shell-posted notifications have no contentIntent, so Priority Inbox must safely KEEP_ORIGINAL
  # (missing_open_original_fallback) rather than cancelling a priority message with no way to open it.
  local tag="e2e-prio-$$"
  post_msg "$tag" "CSE-A Official" "Prof" "Exam hall changed to B-204 tomorrow"
  sleep 3
  refresh_dump
  if grep -q "pkg=com.android.shell.*tag=$tag" "$DUMP_FILE"; then
    pass "English exam update without contentIntent safely kept in place (no lost alert)"
  else
    fail "English exam update $tag was cancelled despite having no contentIntent"
  fi

  local tag2="e2e-hinglish-$$"
  post_msg "$tag2" "DBMS Group" "CR" "kal ki class nahi hogi, sir ne bola"
  sleep 3
  refresh_dump
  if grep -q "pkg=com.android.shell.*tag=$tag2" "$DUMP_FILE"; then
    pass "Hinglish class cancellation without contentIntent safely kept in place"
  else
    fail "Hinglish class cancellation $tag2 was cancelled despite having no contentIntent"
  fi
}

test_held_digest() {
  local tag="e2e-promo-$$"
  post_msg "$tag" "Deals" "Shop" "Flash sale ends tonight, buy now"
  sleep 3
  refresh_dump
  if grep -q "pkg=$APP.*tag=attune-digest" "$DUMP_FILE"; then
    pass "Low-priority promo held in attune-digest summary"
  else
    fail "Low-priority promo did NOT appear in attune-digest"
  fi
  if grep -q "pkg=com.android.shell.*tag=$tag" "$DUMP_FILE"; then
    fail "Source promo notification $tag was NOT cancelled"
  else
    pass "Source promo notification $tag was cancelled"
  fi
}

test_ambiguous_kept() {
  local tag="e2e-ambig-$$"
  post_msg "$tag" "Friends" "Aman" "Where are you?"
  sleep 3
  refresh_dump
  if grep -q "pkg=com.android.shell.*tag=$tag" "$DUMP_FILE"; then
    pass "Ambiguous message preserved in original app (KEEP_ORIGINAL)"
  else
    fail "Ambiguous message $tag was unexpectedly removed"
  fi
}

test_process_restart_recovery() {
  adb shell am kill "$APP" || true
  sleep 4
  refresh_dump
  if grep -A15 "Live notification listeners" "$DUMP_FILE" | grep -qi "$APP"; then
    pass "Listener re-bound after app process kill"
  else
    fail "Listener did NOT re-bind after app process kill"
  fi
  if grep -q "pkg=$APP.*tag=attune-digest" "$DUMP_FILE"; then
    pass "Held digest survived process kill"
  else
    fail "Held digest missing after process kill"
  fi
}

test_doze_and_standby_resilience() {
  adb shell dumpsys deviceidle force-idle >/dev/null 2>&1 || true
  adb shell am set-standby-bucket "$APP" rare >/dev/null 2>&1 || true
  local tag="e2e-doze-$$"
  post_msg "$tag" "Deals" "Shop" "Flash sale ends tonight, buy now"
  sleep 3
  refresh_dump
  if grep -q "pkg=com.android.shell.*tag=$tag" "$DUMP_FILE"; then
    fail "Notification $tag was not processed under Doze + rare standby bucket"
  elif ! grep -q "pkg=$APP.*tag=attune-digest" "$DUMP_FILE"; then
    fail "Attune digest missing after Doze + rare standby bucket test"
  else
    pass "Listener processed and held promo under Doze + rare standby bucket"
  fi
  adb shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
  adb shell am set-standby-bucket "$APP" active >/dev/null 2>&1 || true
}

echo "=== Priority Inbox Emulator E2E Suite ==="
ensure_setup
test_priority_fallback_without_content_intent
test_held_digest
test_ambiguous_kept
test_process_restart_recovery
test_doze_and_standby_resilience

echo "=== Summary: $PASS passed, $FAIL failed ==="
[ "$FAIL" -eq 0 ]
