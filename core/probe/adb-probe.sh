#!/bin/bash
# What Android itself allows around wireless debugging, for starting the hotspot helper without Shizuku.
# usage: adb-probe.sh <shizuku-apk (only as an app that may hold WRITE_SECURE_SETTINGS)> <probe.dex>
set -u
APP=moe.shizuku.privileged.api; T=/data/local/tmp
sh_(){ timeout 40 adb shell "$@" 2>&1 | tr -d '\r'; }
up(){ timeout 200 adb wait-for-device; for i in $(seq 90); do [ "$(sh_ getprop sys.boot_completed)" = 1 ] && return 0; sleep 2; done; return 1; }
state(){ echo "   [$1] adb_enabled=$(sh_ settings get global adb_enabled) adb_wifi_enabled=$(sh_ settings get global adb_wifi_enabled) dev=$(sh_ settings get global development_settings_enabled) tls_port=$(sh_ getprop service.adb.tls.port) persist=$(sh_ getprop persist.adb.tls_server.enable) wifi=$(sh_ dumpsys wifi | grep -m1 -oE 'mWifiInfo SSID: [^,]*, BSSID: [^,]*')"; }
tap(){ sh_ uiautomator dump /sdcard/u.xml >/dev/null; sh_ cat /sdcard/u.xml > u.xml; local xy; xy=$(python3 - "$1" <<'PY'
import re,sys,xml.etree.ElementTree as E
try: r=E.parse("u.xml").getroot()
except Exception: sys.exit(1)
for n in r.iter("node"):
    if (n.get("text") or "").lower().startswith(sys.argv[1].lower()):
        a=list(map(int,re.findall(r"\d+",n.get("bounds")))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
else: sys.exit(1)
PY
) && { sh_ input tap $xy; echo "   tapped: $1"; }; }
echo "=== Android $(sh_ getprop ro.build.version.release) API $(sh_ getprop ro.build.version.sdk) $(sh_ getprop ro.build.fingerprint)"
adb install -r "$1" | tail -1; adb push "$2" $T/probe.dex >/dev/null
sh_ pm grant $APP android.permission.WRITE_SECURE_SETTINGS
echo "   shell may: $(sh_ dumpsys package com.android.shell | grep -oE 'android.permission.(MANAGE_DEBUGGING|WRITE_SECURE_SETTINGS): granted=[a-z]*' | sort -u | tr '\n' ' ')"
echo "   MANAGE_DEBUGGING: $(sh_ pm list permissions -f | grep -A6 'permission:android.permission.MANAGE_DEBUGGING' | grep -oE 'protectionLevel:.*')"
U=$(sh_ dumpsys package $APP | grep -m1 -oE '(userId|appId)=[0-9]+' | cut -d= -f2)
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
app(){ sh_ "su $U sh -c 'CLASSPATH=$T/probe.dex app_process /system/bin Probe $APP $*'"; }
state start

echo "--- 1. an app with WRITE_SECURE_SETTINGS (uid $U) turns wireless debugging on"
app adb_wifi_enabled 1; app adb_enabled; app development_settings_enabled
sleep 3; tap "Always allow"; tap "Allow"; sleep 4; state "after app"
echo "--- 2. the shell user does it"
sh_ "su 2000 settings put global adb_wifi_enabled 0"; sleep 3; state "shell off"
sh_ "su 2000 settings put global adb_wifi_enabled 1"; sleep 3; tap "Always allow"; tap "Allow"; sleep 5; state "shell on"
sh_ dumpsys adb | head -40 | sed 's/^/      /'

echo "--- 3. restart with wireless debugging left on and the network trusted"
adb reboot; sleep 15; up; echo "   booted"
for s in 5 15 25 25; do sleep $s; state "restart +$s"; done
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
echo "   an app now: $(app adb_wifi_enabled 1 | tr '\n' ' ')"; sleep 6; state "app after restart"
sh_ "logcat -d | grep -iE 'AdbDebuggingManager|AdbWifi|adbwifi' | tail -25" | cut -c1-200 | sed 's/^/      /'

echo "--- 4. Wi-Fi off and on again"
sh_ svc wifi disable; sleep 6; state "wifi off"; sh_ svc wifi enable; sleep 20; state "wifi back"

echo "--- 5. does a helper started by adb outlive the debugging switches?"
# a root process outside adb's group carries the test out, because adb itself goes away
cat > drive.sh <<'SH'
echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
L=/data/local/tmp/drive.log; V=$(cat /data/local/tmp/victim.pid)
alive(){ [ -d /proc/$V ] && echo alive || echo DEAD; }
say(){ echo "$1: helper $(alive), adbd $(pidof adbd || echo none), adb_enabled=$(settings get global adb_enabled) wifi=$(settings get global adb_wifi_enabled) dev=$(settings get global development_settings_enabled)" >> $L; }
: > $L; echo "group of the helper: $(cat /proc/$V/cgroup | tr '\n' ' ')" >> $L
say start
settings put global adb_wifi_enabled 0; sleep 6; say "wireless debugging off, USB debugging on"
settings put global development_settings_enabled 0; sleep 6; say "developer options flag off only"
settings put global adb_enabled 0; sleep 10; say "USB debugging off too"
settings put global development_settings_enabled 1; settings put global adb_enabled 1; sleep 8; say "debugging back on"
echo done >> $L
SH
adb push drive.sh $T/drive.sh >/dev/null
sh_ "settings put global adb_enabled 1; settings put global adb_wifi_enabled 1"; sleep 4
adb unroot >/dev/null 2>&1; sleep 5; adb wait-for-device
adb shell "setsid nohup sh -c 'echo \$\$ > $T/victim.pid; exec sleep 88888' >/dev/null 2>&1 &"; sleep 2
echo "   helper pid $(sh_ cat $T/victim.pid) as uid $(sh_ id -u)"
# started through su so that it does not belong to this adb connection for long
adb shell "su 0 setsid nohup sh $T/drive.sh >/dev/null 2>&1 &"; sleep 55
timeout 60 adb wait-for-device; sh_ cat $T/drive.log | sed 's/^/   /'
[ -n "$(sh_ grep done $T/drive.log)" ] || { sleep 20; adb reconnect offline >/dev/null 2>&1; timeout 60 adb wait-for-device; echo "   (again)"; sh_ cat $T/drive.log | sed 's/^/   /'; }
echo "=== PROBE DONE"
