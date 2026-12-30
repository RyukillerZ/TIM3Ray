#!/bin/bash
# What an app with WRITE_SECURE_SETTINGS still sees and may change of Android 17's debugging settings.
# usage: debug-settings-probe.sh <apk of any app that may hold WRITE_SECURE_SETTINGS> <probe.dex>
set -u
APP=moe.shizuku.privileged.api; T=/data/local/tmp
sh_(){ timeout 40 adb shell "$@" 2>&1 | tr -d '\r'; }
up(){ timeout 200 adb wait-for-device; for i in $(seq 90); do [ "$(sh_ getprop sys.boot_completed)" = 1 ] && return 0; sleep 2; done; return 1; }
echo "=== $(sh_ getprop ro.build.fingerprint) sdk_full=$(sh_ getprop ro.build.version.sdk_full)"
adb install -r "$1" | tail -1; adb push "$2" $T/probe.dex >/dev/null
sh_ pm grant $APP android.permission.WRITE_SECURE_SETTINGS
echo "MANAGE_DEBUGGING: $(sh_ pm list permissions -f | grep -A6 'permission:android.permission.MANAGE_DEBUGGING' | grep -oE 'protectionLevel:.*')"
echo "shell may: $(sh_ dumpsys package com.android.shell | grep -oE 'android.permission.(MANAGE_DEBUGGING|WRITE_SECURE_SETTINGS): granted=[a-z]*' | sort -u | tr '\n' ' ')"
echo "--- flags"; sh_ aflags list | grep -iE "debug|adb|redact|developer|settings_?provider|provider.settings" | grep -viE "graphics|bluetooth|camera|nfc|media" | head -60
U=$(sh_ dumpsys package $APP | grep -m1 -oE '(userId|appId)=[0-9]+' | cut -d= -f2)
app(){ sh_ "su $U sh -c 'CLASSPATH=$T/probe.dex app_process /system/bin Probe $APP $*'" | tr '\n' ' ' | cut -c1-300; }
look(){ adb root >/dev/null 2>&1; sleep 4; adb wait-for-device; echo "--- $1: real adb=$(sh_ settings get global adb_enabled) wifi=$(sh_ settings get global adb_wifi_enabled) dev=$(sh_ settings get global development_settings_enabled)"
  for s in development_settings_enabled adb_enabled adb_wifi_enabled boot_count; do echo "   app reads $s: $(app $s)"; done
  echo "   app writes adb_enabled=1: $(app adb_enabled 1)"; echo "   app writes adb_wifi_enabled=0: $(app adb_wifi_enabled 0)"
  echo "   shell writes: $(sh_ 'su 2000 settings put global adb_wifi_enabled 0 && echo ok')"
  echo "   developer screen: $(sh_ cmd package resolve-activity --brief -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS | tail -1)"; }
look "as shipped"
adb root >/dev/null 2>&1; sleep 3
for f in $(sh_ aflags list | awk '{print $1}' | grep -iE "manage_debugging|redact|adb_settings|developer_(mode|options)|debugging_settings|restrict.*(adb|debug)|hide.*(adb|dev)" | head -30); do echo "enable $f: $(sh_ aflags enable $f | tail -1)"; done
adb reboot; sleep 15; up; sleep 10
look "with those flags on"
adb logcat -d | grep -iE "MANAGE_DEBUGGING|redact" | tail -8 | cut -c1-220
exit 0
