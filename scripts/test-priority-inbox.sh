#!/usr/bin/env bash
# Unified Priority Inbox test runner:
#   1. Mobile TypeScript typecheck, Vitest, emoji check, and Expo lint
#   2. Kotlin JVM unit tests (app.attune.attunenative.notification.*)
#   3. Android instrumented tests (:attune-native:connectedDebugAndroidTest)
#   4. Emulator/device E2E adb notification suite (notify-emulator-e2e.sh)
#
# Usage:
#   ./scripts/test-priority-inbox.sh            # runs all layers (auto-boots attune_api35 if no device attached)
#   ./scripts/test-priority-inbox.sh --no-boot  # fails if no adb device/emulator is already running
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MOBILE_DIR="$ROOT/apps/mobile"
ANDROID_DIR="$MOBILE_DIR/android"
E2E_SCRIPT="$MOBILE_DIR/modules/attune-native/android/scripts/notify-emulator-e2e.sh"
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
  if ! "$emu" -list-avds 2>/dev/null | grep -qx "$AVD_NAME"; then
    echo "AVD '$AVD_NAME' not found. Available AVDs:"
    "$emu" -list-avds 2>/dev/null || echo "  (none)"
    echo "Connect a physical Android device with USB debugging or create/specify ATTUNE_AVD."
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

section "1/4 Mobile TypeScript, Emoji Guard, Vitest & Lint"
(
  cd "$MOBILE_DIR"
  npm run typecheck
  npm test
  npm run lint
)

section "2/4 Kotlin JVM Unit Tests (Priority Inbox)"
(
  cd "$ANDROID_DIR"
  ./gradlew :attune-native:testDebugUnitTest --tests "app.attune.attunenative.notification.*" --console=plain
)

section "3/4 Android Instrumented Tests (Priority Inbox)"
ensure_device
adb shell cmd notification allow_listener "app.attune.phone/app.attune.attunenative.notification.AttuneNotificationListenerService" >/dev/null 2>&1 || true
adb shell pm grant app.attune.phone android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
(
  cd "$ANDROID_DIR"
  ./gradlew :attune-native:connectedDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.package=app.attune.attunenative.notification \
    --console=plain
)

section "4/4 Emulator / Device E2E Notification Suite"
echo "Ensuring latest app-debug.apk is installed..."
(cd "$ANDROID_DIR" && ./gradlew :app:installDebug --console=plain)
adb shell "run-as app.attune.phone mkdir -p shared_prefs" 2>/dev/null || true
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <boolean name="adaptation_enabled" value="true" />\n</map>\n' | \
  adb shell "run-as app.attune.phone sh -c 'cat > shared_prefs/attune_notification_settings.xml'" 2>/dev/null || true
adb shell am force-stop app.attune.phone >/dev/null 2>&1 || true
adb shell cmd notification allow_listener "app.attune.phone/app.attune.attunenative.notification.AttuneNotificationListenerService" >/dev/null 2>&1 || true
adb shell pm grant app.attune.phone android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
"$E2E_SCRIPT"

section "ALL PRIORITY INBOX TEST LAYERS PASSED"
