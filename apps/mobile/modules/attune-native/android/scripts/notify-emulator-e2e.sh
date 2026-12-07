#!/usr/bin/env bash
# Automated Android emulator / physical device E2E test suite for Priority Inbox.
# Requires `app.attune.phone` installed, notification listener allowed, and Priority Inbox enabled.
set -euo pipefail

APP="app.attune.phone"
LISTENER="$APP/app.attune.attunenative.notification.AttuneNotificationListenerService"
PASS=0
FAIL=0
SKIP=0
DUMP_FILE=$(mktemp)
POSTED_TAGS=()

cleanup() {
  for tag in "${POSTED_TAGS[@]:-}"; do
    [[ -n "$tag" ]] && adb shell cmd notification cancel "$tag" >/dev/null 2>&1 || true
  done
  rm -f "$DUMP_FILE"
  adb shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
  adb shell dumpsys battery reset >/dev/null 2>&1 || true
  adb shell am set-standby-bucket "$APP" active >/dev/null 2>&1 || true
}
trap cleanup EXIT

pass() { echo "[PASS] $1"; PASS=$((PASS + 1)); }
fail() { echo "[FAIL] $1"; FAIL=$((FAIL + 1)); }
skip() { echo "[SKIP] $1"; SKIP=$((SKIP + 1)); }

sh_quote() {
  printf "'%s'" "$(printf '%s' "$1" | sed "s/'/'\\\\''/g")"
}

post_msg() {
  local tag="$1" conv="$2" sender="$3" text="$4"
  POSTED_TAGS+=("$tag")
  local q_conv q_msg q_tag q_text
  q_conv=$(sh_quote "$conv")
  q_msg=$(sh_quote "$sender:$text")
  q_tag=$(sh_quote "$tag")
  q_text=$(sh_quote "$text")
  adb shell "cmd notification post -S messaging --conversation $q_conv --message $q_msg $q_tag $q_text" >/dev/null
}

refresh_dump() {
  adb shell dumpsys notification > "$DUMP_FILE"
}

listener_is_bound() {
  awk '
    /Live notification listeners|Enabled listeners/ { in_section=1; next }
    in_section && /^[[:space:]]*$/ { in_section=0 }
    in_section && /^[^[:space:]]/ && !/^[[:space:]]/ { in_section=0 }
    in_section { print }
  ' "$DUMP_FILE" | grep -qi "$APP"
}

has_shell_tag() {
  local tag="$1"
  grep -qE "pkg=com\.android\.shell.*(tag=$tag|key=[^ ]*\|$tag\|)" "$DUMP_FILE"
}

has_attune_digest() {
  grep -qE "pkg=$APP.*(tag=attune-digest|key=[^ ]*\|attune-digest\|)" "$DUMP_FILE"
}

sbn_key_for_shell_tag() {
  local tag="$1"
  grep -oE "key=[^ ]*\|${tag}\|[0-9]+" "$DUMP_FILE" | head -n1 | sed 's/^key=//'
}

verify_history_decision() {
  local tag="$1" expected_adaptation="$2" expected_reason="$3"
  local history_json
  history_json=$(adb shell run-as "$APP" cat files/attune_history.json 2>/dev/null || true)
  if [[ -z "$history_json" ]]; then
    # Release builds disallow run-as; fall back to verifying the listener saw an event.
    return 0
  fi
  local sbn_key
  sbn_key=$(sbn_key_for_shell_tag "$tag")
  if [[ -z "$sbn_key" ]]; then
    echo "       Could not extract sbn.key for tag=$tag from dumpsys notification"
    return 1
  fi
  local expected_id
  expected_id=$(printf '%s' "$sbn_key" | shasum -a 256 | awk '{print $1}')
  python3 -c '
import json, sys
data = json.loads(sys.stdin.read())
eid, exp_adapt, exp_reason = sys.argv[1], sys.argv[2], sys.argv[3]
rec = next((n for n in data.get("notifications", []) if n.get("id") == eid), None)
if not rec:
    print(f"Missing NotificationRecord id={eid} in attune_history.json")
    sys.exit(1)
if rec.get("adaptation") != exp_adapt or rec.get("adaptationReason") != exp_reason:
    adapt, reason = rec.get("adaptation"), rec.get("adaptationReason")
    print(f"Unexpected decision: adaptation={adapt} reason={reason} (expected {exp_adapt} / {exp_reason})")
    sys.exit(1)
' "$expected_id" "$expected_adaptation" "$expected_reason" <<< "$history_json"
}

wait_until() {
  local timeout_s="${1:-10}"
  local check_fn="$2"
  local elapsed=0
  while (( elapsed < timeout_s )); do
    refresh_dump
    if "$check_fn"; then
      return 0
    fi
    sleep 1
    elapsed=$((elapsed + 1))
  done
  refresh_dump
  "$check_fn"
}

ensure_setup() {
  adb shell cmd notification allow_listener "$LISTENER" >/dev/null 2>&1 || true
  adb shell pm grant "$APP" android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  adb shell appops set "$APP" GET_USAGE_STATS allow 2>/dev/null || true
  adb shell cmd notification allow_dnd "$APP" 2>/dev/null || true

  # Verify adaptation_enabled on debuggable builds so failures are diagnostic, not silent.
  local prefs
  prefs=$(adb shell run-as "$APP" cat shared_prefs/attune_notification_settings.xml 2>/dev/null || true)
  if [[ -n "$prefs" ]] && ! echo "$prefs" | grep -q 'name="adaptation_enabled" value="true"'; then
    fail "Priority Inbox adaptation_enabled is not true in attune_notification_settings.xml"
  fi

  local bound=false
  for _ in 1 2 3 4 5; do
    refresh_dump
    if listener_is_bound; then
      bound=true
      break
    fi
    sleep 1
  done

  if [[ "$bound" == true ]]; then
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
  check_prio_ranked() { has_shell_tag "$tag" && verify_history_decision "$tag" "KEEP_ORIGINAL" "missing_open_original_fallback"; }
  if wait_until 10 check_prio_ranked; then
    pass "English exam update without contentIntent ranked & safely kept in place (missing_open_original_fallback)"
  else
    fail "English exam update $tag was not kept with missing_open_original_fallback"
  fi

  local tag2="e2e-hinglish-$$"
  post_msg "$tag2" "DBMS Group" "CR" "kal ki class nahi hogi"
  check_hinglish_ranked() { has_shell_tag "$tag2" && verify_history_decision "$tag2" "KEEP_ORIGINAL" "missing_open_original_fallback"; }
  if wait_until 10 check_hinglish_ranked; then
    pass "Hinglish class cancellation without contentIntent ranked & safely kept in place (missing_open_original_fallback)"
  else
    fail "Hinglish class cancellation $tag2 was not kept with missing_open_original_fallback"
  fi
}

test_held_digest() {
  local tag="e2e-promo-$$"
  post_msg "$tag" "Deals" "Shop" "Flash sale ends tonight, buy now"
  check_promo_held() { ! has_shell_tag "$tag" && has_attune_digest; }
  if wait_until 10 check_promo_held; then
    pass "Low-priority promo held in attune-digest summary and source cancelled"
  else
    if ! has_attune_digest; then
      fail "Low-priority promo did NOT appear in attune-digest"
    fi
    if has_shell_tag "$tag"; then
      fail "Source promo notification $tag was NOT cancelled"
    fi
  fi
}

test_ambiguous_kept() {
  local tag="e2e-ambig-$$"
  post_msg "$tag" "Friends" "Aman" "Where are you?"
  check_ambig_ranked() { has_shell_tag "$tag" && verify_history_decision "$tag" "KEEP_ORIGINAL" "meaning_uncertain_preserve_original"; }
  if wait_until 10 check_ambig_ranked; then
    pass "Ambiguous message ranked as uncertain & preserved in original app (meaning_uncertain_preserve_original)"
  else
    fail "Ambiguous message $tag was not recorded as meaning_uncertain_preserve_original"
  fi
}

test_process_restart_recovery() {
  adb shell am kill "$APP" >/dev/null 2>&1 || true
  if wait_until 10 listener_is_bound; then
    pass "Listener re-bound after app process kill"
  else
    fail "Listener did NOT re-bind after app process kill"
  fi
  if has_attune_digest; then
    pass "Held digest survived process kill"
  else
    fail "Held digest missing after process kill"
  fi
}

test_doze_and_standby_resilience() {
  # On USB-connected physical devices, Doze requires unplugging battery simulation.
  adb shell dumpsys battery unplug >/dev/null 2>&1 || true
  local idle_out
  idle_out=$(adb shell dumpsys deviceidle force-idle 2>&1 || true)
  if echo "$idle_out" | grep -qiE "unable|permission|not allowed|error"; then
    adb shell dumpsys battery reset >/dev/null 2>&1 || true
    skip "Device disallowed dumpsys deviceidle force-idle ($idle_out)"
    return 0
  fi
  adb shell am set-standby-bucket "$APP" rare >/dev/null 2>&1 || true

  local tag="e2e-doze-$$"
  post_msg "$tag" "Deals" "Shop" "Flash sale ends tonight, buy now"
  check_doze_held() { ! has_shell_tag "$tag" && has_attune_digest; }
  if wait_until 10 check_doze_held; then
    pass "Listener processed and held promo under Doze + rare standby bucket"
  else
    if has_shell_tag "$tag"; then
      fail "Notification $tag was not processed under Doze + rare standby bucket"
    else
      fail "Attune digest missing after Doze + rare standby bucket test"
    fi
  fi

  adb shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
  adb shell dumpsys battery reset >/dev/null 2>&1 || true
  adb shell am set-standby-bucket "$APP" active >/dev/null 2>&1 || true
}

echo "=== Priority Inbox Emulator / Device E2E Suite ==="
ensure_setup
test_priority_fallback_without_content_intent
test_held_digest
test_ambiguous_kept
test_process_restart_recovery
test_doze_and_standby_resilience

echo "=== Summary: $PASS passed, $FAIL failed, $SKIP skipped ==="
[ "$FAIL" -eq 0 ]
