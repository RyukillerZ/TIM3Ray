#!/bin/bash
# Android's own idle timer of the hotspot: can the shell user switch it off and back, and does it then hold?
set -u; J=$ANDROID_HOME/platforms/$(ls $ANDROID_HOME/platforms | sort -V | tail -1)/android.jar; B=$ANDROID_HOME/build-tools/$(ls $ANDROID_HOME/build-tools | sort -V | tail -1)
mkdir -p cls && javac -nowarn -source 11 -target 11 -cp "$J" -d cls core/audit/Probe.java 2>&1 | grep -v warning; "$B/d8" --min-api 30 --lib "$J" --output . cls/Probe.class; zip -q probe.jar classes.dex; adb push probe.jar /data/local/tmp/ >/dev/null
p(){ adb shell "CLASSPATH=/data/local/tmp/probe.jar app_process / Probe $*" 2>&1 | tr -d '\r' | grep -v "^WARNING\|^$" | head -${LINES_MAX:-6} | sed 's/^/  /'; }
echo "=== Android $(adb shell getprop ro.build.version.release_or_codename | tr -d '\r')"; adb shell id | cut -c1-40
adb unroot >/dev/null 2>&1; sleep 4; adb wait-for-device
p state; echo "off:"; p set off; adb shell dumpsys wifi | grep -iE "AutoShutdown(Enabled)? ?=|mAutoShutdownEnabled|ShutdownTimeoutMillis" | head -3 | cut -c1-220; echo "and back on:"; p set on
echo "a hotspot with a 20 s timer:"; p set on 20000; p start; for i in 1 2 3 4 5 6 7 8 9; do sleep 5; echo "  $((i*5)) s: $(p state | tail -1)"; done
echo "the same with the timer off:"; p stop; sleep 3; p set off 20000; p start; for i in 1 2 3 4 5 6 7 8 9; do sleep 5; echo "  $((i*5)) s: $(p state | tail -1)"; done; p stop; p set on 0
adb shell dumpsys wifi | grep -iE "SoftApManager|TIMEOUT|hostapd" | tail -12 | cut -c1-200
