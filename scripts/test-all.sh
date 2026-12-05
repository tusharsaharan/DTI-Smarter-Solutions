#!/usr/bin/env bash
# Unified test runner for all 5 Attune features:
#   1. Mobile TypeScript, Emoji Guard, Vitest (all 5 features) & Expo Lint
#   2. Kotlin JVM Unit Tests (all 5 features: notification, keyboard, focus, dnd, context, attention, ambient, history)
#   3. Android Instrumented Tests on real Android OS / attune_api35 (all 5 features)
#   4. Priority Inbox Emulator/Device E2E Notification Suite
#   5. Federated Learning Server (server/fl) pytest if available
#
# Usage:
#   ./scripts/test-all.sh            # runs all layers (auto-boots attune_api35 if no device attached)
#   ./scripts/test-all.sh --no-boot  # fails if no adb device/emulator is already running
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MOBILE_DIR="$ROOT/apps/mobile"
ANDROID_DIR="$MOBILE_DIR/android"
E2E_SCRIPT="$MOBILE_DIR/modules/attune-native/android/scripts/notify-emulator-e2e.sh"
FL_DIR="$ROOT/server/fl"
SDK_DIR="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
AVD_NAME="${ATTUNE_AVD:-attune_api35}"
AUTO_BOOT=true

if [[ "${1:-}" == "--no-boot" ]]; then
  AUTO_BOOT=false
fi

export PATH="$SDK_DIR/platform-tools:$SDK_DIR/emulator:$PATH"

section() {
  echo ""
  echo "================================================================"
  echo "  $1"
  echo "================================================================"
}

ensure_device() {
  if adb devices | awk 'NR>1 && $2=="device"{found=1} END{exit !found}'; then
    return 0
  fi
  if [[ "$AUTO_BOOT" == false ]]; then
    echo "No adb device/emulator attached and --no-boot was specified."
    exit 1
  fi
  local emu="$SDK_DIR/emulator/emulator"
  if [[ ! -x "$emu" ]]; then
    echo "Android emulator not found at $emu"
    exit 1
  fi
  echo "No device attached. Booting AVD '$AVD_NAME'..."
  nohup "$emu" -avd "$AVD_NAME" -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect >/tmp/attune-emulator.log 2>&1 &
  adb wait-for-device
  until [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do
    sleep 2
  done
  echo "AVD '$AVD_NAME' booted."
}

section "1/5 Mobile TypeScript, Emoji Guard, Vitest & Lint (All Features)"
(
  cd "$MOBILE_DIR"
  npm run typecheck
  npm test
  npm run lint
)

section "2/5 Kotlin JVM Unit Tests (All 5 Features)"
(
  cd "$ANDROID_DIR"
  ./gradlew :attune-native:testDebugUnitTest --console=plain
)

section "3/5 Android Instrumented Tests (Real Android Environment, All 5 Features)"
ensure_device
adb shell cmd notification allow_listener "app.attune.phone/app.attune.attunenative.notification.AttuneNotificationListenerService" >/dev/null 2>&1 || true
adb shell pm grant app.attune.phone android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb shell appops set app.attune.phone GET_USAGE_STATS allow >/dev/null 2>&1 || true
adb shell cmd notification allow_dnd app.attune.phone >/dev/null 2>&1 || true
(
  cd "$ANDROID_DIR"
  ./gradlew :attune-native:connectedDebugAndroidTest --console=plain
)

section "4/5 Priority Inbox Emulator / Device E2E Suite"
if ! adb shell pm list packages app.attune.phone | grep -q "app.attune.phone"; then
  echo "Installing app-debug.apk..."
  (cd "$ANDROID_DIR" && ./gradlew :app:installDebug --console=plain)
fi
"$E2E_SCRIPT"

section "5/5 Federated Learning Server Tests (server/fl)"
if [[ -x "$FL_DIR/.venv/bin/pytest" ]]; then
  (cd "$FL_DIR" && ./.venv/bin/pytest)
elif command -v pytest >/dev/null 2>&1; then
  (cd "$FL_DIR" && pytest)
else
  echo "[SKIP] pytest not installed (create server/fl/.venv with requirements-dev.txt to enable)"
fi

section "ALL AUTOMATED TEST SUITES FINISHED"
