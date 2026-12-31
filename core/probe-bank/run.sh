#!/bin/bash
set -u; T=/data/local/tmp; APK=$1
s(){ timeout 40 adb shell "$@" 2>&1 | tr -d '\r'; }
echo "=== Android $(s getprop ro.build.version.release) API $(s getprop ro.build.version.sdk)"
adb install -r "$APK" | tail -1; s pm grant probe.bank android.permission.WRITE_SECURE_SETTINGS; s dumpsys package probe.bank | grep -E 'WRITE_SECURE|targetSdk'
echo "shell can grant it: rc shown above; tcp.port at boot=[$(s getprop service.adb.tcp.port)]"
adb push core/probe-bank/drive.sh $T/drive-bank.sh >/dev/null
adb shell "su 0 setsid nohup sh $T/drive-bank.sh >/dev/null 2>&1 &"
for i in $(seq 1 40); do sleep 10; timeout 20 adb reconnect offline >/dev/null 2>&1; [ -n "$(timeout 15 adb shell grep done $T/bank.log 2>/dev/null)" ] && break; done
s cat $T/bank.log | sed 's/^/  /'
echo "--- 7. the shell user asks adbd itself for a TCP port, then to close it (host side)"
timeout 20 adb tcpip 5577; sleep 6; timeout 60 adb wait-for-device; echo "  after tcpip: port=$(s getprop service.adb.tcp.port) listen=$(s ss -ltn | grep 5577 | awk '{print $4}' | tr '\n' ' ')"
timeout 20 adb usb; sleep 6; timeout 60 adb wait-for-device; echo "  after usb: port=$(s getprop service.adb.tcp.port) listen=$(s ss -ltn | grep 5577 | awk '{print $4}' | tr '\n' ' ')"
echo "=== BANK PROBE DONE"
