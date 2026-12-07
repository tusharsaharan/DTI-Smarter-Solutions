#!/usr/bin/env bash
# Installs the Android 15 (API 35) emulator system image + `attune_api35` AVD if missing,
# boots the emulator, enables Priority Inbox adaptation on the debug build, and runs
# all 4 Priority Inbox test layers (TS/Vitest, Kotlin JVM, AndroidTest, and adb E2E).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK_DIR="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
AVD_NAME="${ATTUNE_AVD:-attune_api35}"
APP="app.attune.phone"

ARCH="x86_64"
if [[ "$(uname -m)" == "arm64" ]]; then
  ARCH="arm64-v8a"
fi
SYS_IMG="system-images;android-35;google_apis;${ARCH}"

SDKMANAGER="$SDK_DIR/cmdline-tools/latest/bin/sdkmanager"
AVDMANAGER="$SDK_DIR/cmdline-tools/latest/bin/avdmanager"
EMULATOR="$SDK_DIR/emulator/emulator"
export PATH="$SDK_DIR/platform-tools:$SDK_DIR/emulator:$PATH"

for bin in "$SDKMANAGER" "$AVDMANAGER" "$EMULATOR"; do
  if [[ ! -x "$bin" ]]; then
    echo "Missing required Android SDK tool: $bin"
    echo "Install Android SDK Command-line Tools and Emulator in Android Studio or set ANDROID_HOME."
    exit 1
  fi
done

echo "1/4 Checking Android 15 system image ($SYS_IMG)..."
if ! "$SDKMANAGER" --list_installed 2>/dev/null | grep -q "$SYS_IMG"; then
  yes | "$SDKMANAGER" --licenses >/dev/null 2>&1 || true
  "$SDKMANAGER" "$SYS_IMG"
fi

echo "2/4 Checking AVD '$AVD_NAME'..."
if ! "$EMULATOR" -list-avds 2>/dev/null | grep -qx "$AVD_NAME"; then
  echo "no" | "$AVDMANAGER" create avd \
    --name "$AVD_NAME" \
    --package "$SYS_IMG" \
    --device "pixel_7" \
    --force || echo "no" | "$AVDMANAGER" create avd --name "$AVD_NAME" --package "$SYS_IMG" --force
fi

echo "3/4 Booting emulator if no adb device is attached..."
if ! adb devices | awk 'NR>1 && $2=="device"{found=1} END{exit !found}'; then
  nohup "$EMULATOR" -avd "$AVD_NAME" -no-audio -no-boot-anim -gpu auto >/tmp/attune-emulator.log 2>&1 &
  adb wait-for-device
  until [[ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == "1" ]]; do
    sleep 2
  done
  # Dismiss lockscreen if present
  adb shell wm dismiss-keyguard >/dev/null 2>&1 || true
fi

echo "4/4 Running Priority Inbox test suites..."
# Ensure debug APK is installed and Priority Inbox adaptation is enabled for the E2E suite.
if ! adb shell pm list packages "$APP" | grep -q "$APP"; then
  (cd "$ROOT/apps/mobile/android" && ./gradlew :app:installDebug --console=plain)
fi
adb shell "run-as $APP mkdir -p shared_prefs" 2>/dev/null || true
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <boolean name="adaptation_enabled" value="true" />\n</map>\n' | \
  adb shell "run-as $APP sh -c 'cat > shared_prefs/attune_notification_settings.xml'" 2>/dev/null || true

exec "$ROOT/scripts/test-priority-inbox.sh" --no-boot
