#!/usr/bin/env bash
# Emulator smoke test: install the APK the user has now, open it, update to the new APK on top (same data, like the
# phone), turn on phone control, open the app, the live wallpaper preview and another app, and fail if Sofia crashed
# or stopped responding. Usage: smoke.sh OLD_APK_OR_EMPTY NEW_APK
set -u
OLD="${1:-}"
NEW="$2"
PKG=com.mia.ai
LOG=smoke-logcat.txt
step() { echo "::group::$*"; }
end() { echo "::endgroup::"; }

adb wait-for-device
adb shell 'while [ "$(getprop sys.boot_completed)" != "1" ]; do sleep 2; done'
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0

if [ -n "$OLD" ] && [ -f "$OLD" ]; then
  step "Install the previous APK and open it"
  adb install -r -g "$OLD" || { echo "previous APK did not install"; }
  adb shell am start -W -n $PKG/.MainActivity
  sleep 20
  end
fi

adb logcat -c
step "Update to the new APK over it"
adb install -r -g "$NEW" || { echo "::error::new APK did not install over the old one"; exit 1; }
end

step "Turn on phone control (accessibility) and open Sofia"
adb shell settings put secure enabled_accessibility_services $PKG/$PKG.phone.SofiaAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell am start -W -n $PKG/.MainActivity
sleep 25
end

step "Live wallpaper preview"
adb shell am start -W -a android.service.wallpaper.CHANGE_LIVE_WALLPAPER \
  --ecn android.service.wallpaper.extra.LIVE_WALLPAPER_COMPONENT $PKG/$PKG.wallpaper.SofiaWallpaperService || true
sleep 15
end

step "Another app on screen (phone control sees its events), then back to Sofia"
adb shell am start -W -a android.settings.SETTINGS || true
sleep 5
adb shell input swipe 500 1500 500 500 300 || true
sleep 3
adb shell input keyevent KEYCODE_HOME
sleep 3
adb shell am start -W -n $PKG/.MainActivity
sleep 15
end

adb logcat -d > "$LOG"
fail=0
if grep -A4 "FATAL EXCEPTION" "$LOG" | grep -q "Process: $PKG"; then
  echo "::error::Sofia crashed"; grep -A40 "FATAL EXCEPTION" "$LOG" | head -120; fail=1
fi
if grep -q "ANR in $PKG" "$LOG"; then
  echo "::error::Sofia stopped responding (ANR)"; grep -A20 "ANR in $PKG" "$LOG" | head -60; fail=1
fi
if [ -z "$(adb shell pidof $PKG | tr -d '\r')" ]; then
  echo "::error::Sofia's process is not running at the end"; fail=1
fi
if [ "$fail" = 0 ]; then
  echo "Smoke test passed: updated over the previous APK, opened, wallpaper preview, phone control on, no crash."
  grep -E "CourierControl|Courier|SofiaA11y|WakeWord" "$LOG" | tail -20 || true
fi
exit $fail
