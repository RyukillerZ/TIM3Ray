#!/bin/bash
# Android 11 and 12: before Google's hotspot module is updated TIM3Ray must say so and offer nothing that
# cannot work; then the module is updated as Google Play would, and the phone restarts.
# usage: hotspot-module.sh <apk> <newer module.apex>
set -u
P=my.tim3.ray; bad=0
sh_(){ adb shell "$@" 2>&1 | tr -d '\r'; }
texts(){ sh_ uiautomator dump /sdcard/u.xml >/dev/null; sh_ cat /sdcard/u.xml | grep -oE "text=(\"[^\"]+\"|'[^']+')" | cut -c6- | tr '\n' ' '; }
adb shell settings put global hide_error_dialogs 1; adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null
adb install -r "$1" | tail -1
wake(){ sh_ input keyevent 82; case "$(texts)" in *"responding"*) sh_ input keyevent BACK; sleep 2;; esac; }
for i in 1 2 3; do wake; sleep 3; done
# not exported: only root may open it
adb root >/dev/null; sleep 4; adb wait-for-device; sh_ am start -W -n $P/com.v2ray.ang.ui.TetherActivity >/dev/null; sleep 8; T=$(texts)
for i in 1 2 3 4 5; do echo "$T" | grep -q "newer hotspot part" && break; wake; sleep 3
  sh_ am force-stop $P; sh_ am start -W -n $P/com.v2ray.ang.ui.TetherActivity >/dev/null; sleep 8; T=$(texts); done
echo "  screen: $(echo "$T" | cut -c1-500)"; adb exec-out screencap -p > "${SMOKE_OUT:-.}/m1-needs-update.png"
echo "$T" | grep -q "newer hotspot part" && echo "OK   old module: TIM3Ray asks for the Google Play system update" || { echo "FAIL old module not noticed"; bad=1; }
echo "$T" | grep -q "Set up (once)" && { echo "FAIL the setup is offered though it cannot work"; bad=1; }
# the Hotspot tab, as a user gets there: the last thing on the screen with that name
sh_ am start -W -n $P/com.v2ray.ang.ui.main.MainActivity >/dev/null; sleep 5; sh_ uiautomator dump /sdcard/u.xml >/dev/null
sh_ input tap $(sh_ cat /sdcard/u.xml | grep -oE 'text="Hotspot"[^>]*bounds="[^"]*"' | grep -oE '\[[0-9]+,[0-9]+\]' | tail -2 | tr -c '0-9\n' ' ' | awk '{x+=$1;y+=$2} END{print int(x/2), int(y/2)}'); sleep 3; T=$(texts)
adb exec-out screencap -p > "${SMOKE_OUT:-.}/m2-tab.png"; echo "  tab: $(echo "$T" | cut -c1-600)"
echo "$T" | grep -q '"Share by proxy and QR code"' && echo "OK   the older way is offered meanwhile" || { echo "FAIL no other way offered"; bad=1; }
adb uninstall $P >/dev/null; adb install --staged "$2" 2>&1 | tail -1; sleep 3; adb reboot; sleep 15; timeout 240 adb wait-for-device
for i in $(seq 120); do [ "$(sh_ getprop sys.boot_completed)" = 1 ] && break; sleep 2; done; sleep 20
echo "  module now: $(sh_ cmd package list packages --apex-only --show-versioncode | grep tether)"
exit $bad
