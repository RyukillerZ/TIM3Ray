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
adb root >/dev/null 2>&1; sleep 4; adb wait-for-device
echo "--- flags"; sh_ aflags list | grep -E "redacted_value|manage_debugging|developer_options|^android.provider|^com.android.server.adb|^android.debug|settings_provider" | head -40
U=$(sh_ dumpsys package $APP | grep -m1 -oE '(userId|appId)=[0-9]+' | cut -d= -f2); echo "uid of the app: $U"
app(){ sh_ "su $U sh -c 'CLASSPATH=$T/probe.dex app_process /system/bin Probe $APP $*'" | tr '\n' ' ' | cut -c1-300; }
look(){ adb root >/dev/null 2>&1; sleep 4; adb wait-for-device; echo "--- $1: real adb=$(sh_ settings get global adb_enabled) wifi=$(sh_ settings get global adb_wifi_enabled) dev=$(sh_ settings get global development_settings_enabled)"
  for s in development_settings_enabled adb_enabled adb_wifi_enabled boot_count; do echo "   app reads $s: $(app $s)"; done
  echo "   app writes adb_enabled=1: $(app adb_enabled 1)"; echo "   app writes adb_wifi_enabled=0: $(app adb_wifi_enabled 0)"
  echo "   shell writes: $(sh_ 'su 2000 settings put global adb_wifi_enabled 0 && echo ok')"
  echo "   developer screen: $(sh_ cmd package resolve-activity --brief -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS | tail -1)"; }
look "as shipped"
sh_ logcat -d -b crash | head -30 | cut -c1-200
echo "--- as the user's app, plainly"
for s in development_settings_enabled adb_enabled adb_wifi_enabled; do echo "   run as $U: $s=$(sh_ "su $U settings get global $s")"; done
echo "   put: $(sh_ "su $U settings put global adb_enabled 1" | head -3)"
exit 0
