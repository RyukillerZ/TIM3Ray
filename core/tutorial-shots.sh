#!/bin/bash
# Pictures for the hotspot tutorial: the real setup, daily use and the first use after a restart, at a phone's
# size, each with the positions of what is on the screen. Not a test: it goes on when a step looks different.
# usage: tutorial-shots.sh <apk> <server-xray> <static-busybox>
H=$(dirname "$(realpath "$0")")/tether-embedded.sh
adb shell wm size 1080x2400; adb shell wm density 420
source <(sed '/^# ---- 1\. the setup/,$d' "$H")
adb shell settings put secure navigation_mode 2 >/dev/null 2>&1; adb shell cmd overlay enable com.android.internal.systemui.navbar.gestural >/dev/null 2>&1
adb shell settings put global hide_error_dialogs 1
clean(){ adb shell settings put global sysui_demo_allowed 1; local d="am broadcast -a com.android.systemui.demo -e command"
  adb shell "$d enter; $d clock -e hhmm 1000; $d battery -e level 90 -e plugged false; $d network -e wifi show -e level 4 -e fully true; $d network -e mobile show -e level 4 -e datatype 5g; $d notifications -e visible false" >/dev/null 2>&1; }
S(){ dump; cp ui.xml "$OUT/$1.xml" 2>/dev/null; shot "$1"; echo "shot $1: $(grep -o 'text="[^"]\+"' ui.xml | cut -c6- | tr '\n' ' ' | cut -c1-260)"; }
up(){ adb shell input swipe 540 1800 540 700 ${1:-300}; sleep 1; }
main(){ adb shell am start -W -n $PKG/com.v2ray.ang.ui.main.MainActivity >/dev/null 2>&1; sleep 3; }
home(){ main; tap "Home"; sleep 1; }
only(){ python3 - "$1" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse("ui.xml").getroot().iter("node"):
    if n.get("text") == sys.argv[1]:
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break
PY
}
press(){ dump; local xy; xy=$(only "$1"); [ -n "$xy" ] && { adb shell input tap $xy; sleep 2; return 0; }; echo "  no '$1'"; return 1; }
clean
adb shell svc wifi enable; wait_for 40 sh -c "adb shell cmd wifi status | grep -q 'connected to'"
L=$(python3 -c "import urllib.parse;print(urllib.parse.quote('vless://$U@10.0.2.2:$PA?type=tcp&security=none&encryption=none#VPN%20Saya',safe=''))")
main; adb shell "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$L' $PKG" >/dev/null 2>&1; sleep 4; main
adb shell pm revoke $PKG android.permission.POST_NOTIFICATIONS; adb shell pm clear-permission-flags $PKG android.permission.POST_NOTIFICATIONS user-set user-fixed; sleep 2
home; S 01-home; tap "Hotspot"; sleep 2; S 02-setup
# ---- Wi-Fi and Developer options, as a user finds them
adb shell am start -W -a android.settings.WIFI_SETTINGS >/dev/null 2>&1; sleep 3; S 03-wifi
adb shell settings put global development_settings_enabled 0
adb shell am start -W -a android.settings.SETTINGS >/dev/null 2>&1; sleep 2; S 04-settings; for i in 1 2 3 4; do up 200; done; S 05-settings-end
adb shell am start -W -a android.settings.DEVICE_INFO_SETTINGS >/dev/null 2>&1; sleep 3; S 06-about; for i in 1 2 3 4 5 6; do up 200; done; S 07-build-number
XY=$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
try:
    for n in ET.parse("ui.xml").getroot().iter("node"):
        if n.get("text") == "Build number": a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds"))); print((a + c) // 2, (b + d) // 2); break
except Exception: pass
PY
); XY=${XY:-300 2230}; echo "  build number at $XY"
for i in 1 2 3 4 5 6 7; do adb shell input tap $XY; sleep 0.3; done; sleep 0.4; shot 08-developer; sleep 3
echo "  developer: $(adb shell settings get global development_settings_enabled)"; adb shell settings put global development_settings_enabled 1
# ---- the setup
main; tap "Hotspot"; sleep 1; tap "Set up (once)"; sleep 3; S 10-notifications; press "Allow"; sleep 3; S 11-developer-options
seen "Wireless debugging" || for i in $(seq 1 15); do up; seen "Wireless debugging" && break; done
S 12-wireless-row; press "Wireless debugging"; S 13-wireless-off
press "Use wireless debugging" || press "Wireless debugging"; sleep 1; S 14-allow
seen "Allow wireless debugging?" && { press "OK"; S 14-allow-b; }
press "Always allow on this network"; press "Allow"; sleep 2; S 15-wireless-on
seen "Pair device with pairing code" || { press "Use wireless debugging"; press "Allow"; sleep 3; S 15-wireless-on; }
press "Pair device with pairing code"; sleep 2; S 16-code
CODE=$(grep -oE 'text="[0-9]{6}"' ui.xml | head -1 | tr -dc 0-9); echo "  code: ${#CODE} digits"; sleep 4
adb shell cmd statusbar expand-notifications; sleep 2; S 17-shade
seen "Enter code" || { XY=$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
mid = lambda n: [int(v) for v in re.findall(r"\d+", n.get("bounds"))]
N = list(ET.parse("ui.xml").getroot().iter("node"))
o = [mid(n) for n in N if (n.get("text") or "").startswith("TIM3Ray hotspot setup")]; f = [mid(n) for n in N if n.get("content-desc") == "Expand"]
if o and f: b = min(f, key=lambda b: abs(b[1] - o[0][1])); print((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
PY
); [ -n "$XY" ] && adb shell input tap $XY; sleep 2; S 17-shade-open; }
tap "Enter code"; sleep 2; S 18-typing; adb shell input text "$CODE"; sleep 1; S 19-typed
r "echo 1 > /data/local/tmp/guard.wait"; adb shell input keyevent 66; sleep 14; back 60; clean
adb shell cmd statusbar expand-notifications; sleep 2; S 20-done; adb shell cmd statusbar collapse; sleep 1
echo "  paired: $(adb shell dumpsys package $PKG | grep -c 'WRITE_SECURE_SETTINGS: granted=true')"
# ---- daily use
main; for i in 1 2 3 4; do seen "Turn on hotspot" && break; main; tap "Hotspot"; sleep 1; done; S 21-ready
home; tap "Start service"; wait_for 30 tun_up; sleep 5; S 22-connected
tap "Hotspot"; sleep 1; r "echo 1 > /data/local/tmp/guard.wait"; shot 23-starting; sleep 12; back 60; wait_for 30 hotspot_on; clean; join; sleep 4
home; S 24-home-on; adb shell "input tap $(only Hotspot)"; sleep 1; dump
P=$(python3 - <<'PY'
import re, xml.etree.ElementTree as ET
b = [[int(v) for v in re.findall(r"\d+", n.get("bounds"))] for n in ET.parse("ui.xml").getroot().iter("node") if n.get("text") == "Hotspot"]
if b: m = max(b, key=lambda x: x[1]); print((m[0] + m[2]) // 2, (m[1] + m[3]) // 2)
PY
)
sleep 8; back 60; clean; adb shell input tap $P; sleep 2; S 25-tab-off; tap "Turn on hotspot"; sleep 12; back 60; wait_for 30 hotspot_on; join; sleep 4; clean; S 26-tab-on
up; S 27-tab-modes; up; S 28-tab-guide; tap "Bank apps and restarts"; sleep 1; up; S 29-guide
adb shell am start -W -a android.settings.TETHER_SETTINGS >/dev/null 2>&1; sleep 2; S 30-android-hotspot
main; for i in 1 2 3; do adb shell input swipe 540 900 540 1900 200; done; tap "Turn off"; sleep 8; back 60; clean; S 31-off
# ---- after a restart
adb shell svc wifi disable; r "settings put global boot_count 99"; adb shell am force-stop $PKG; sleep 5; back 60
r "am broadcast -a android.intent.action.BOOT_COMPLETED -n $PKG/com.v2ray.ang.receiver.BootReceiver" >/dev/null 2>&1; sleep 4; back 30; clean
main; tap "Hotspot"; sleep 1; dump; seen "Turn on hotspot" || tap "Hotspot"; S 40-restart; tap "Turn on hotspot"; sleep 25; back 60; clean; S 41-needs-wifi
adb shell cmd statusbar expand-settings; sleep 2; S 42-quick; adb shell cmd statusbar collapse
adb shell svc wifi enable; wait_for 40 sh -c "adb shell cmd wifi status | grep -q 'connected to'"; sleep 3; clean
tap "Turn on hotspot"; sleep 10; back 60; sleep 10; clean; S 43-after-wifi
seen "Open Wireless debugging" && { up; tap "Open Wireless debugging"; sleep 3; S 44-wireless; press "Wireless debugging"; S 45-wireless-page; press "Use wireless debugging"; press "OK"; S 46-wireless-allowed; }
echo done; exit 0
