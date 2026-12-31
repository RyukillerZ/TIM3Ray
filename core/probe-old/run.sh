#!/bin/bash
# usage: run.sh <probe.dex> <directory with newer hotspot modules>
sh_(){ timeout 90 adb shell "$@" 2>&1 | tr -d '\r'; }
up(){ timeout 240 adb wait-for-device; for i in $(seq 120); do [ "$(sh_ getprop sys.boot_completed)" = 1 ] && return 0; sleep 2; done; return 1; }
ver(){ sh_ "cmd package list packages --apex-only --show-versioncode" | grep -i tether; }
probe(){ adb push "$1" /data/local/tmp/p.dex >/dev/null; sh_ "CLASSPATH=/data/local/tmp/p.dex app_process / OldProbe" | grep '^P ' | cut -c1-330; }
echo "=== $(sh_ getprop ro.build.fingerprint) patch $(sh_ getprop ro.build.version.security_patch) updatable=$(sh_ getprop ro.apex.updatable)"
sh_ id; echo "--- as shipped: $(ver)"; probe "$1"
M=$(ls "$2"/*.apex 2>/dev/null | sort -V); [ "$(sh_ getprop ro.build.version.sdk)" = 29 ] && M=; [ "$(sh_ getprop ro.build.version.sdk)" = 30 ] && M=$(ls "$2"/m34.apex)
for f in $M; do
  echo "--- installing $(basename $f)"; adb install --staged "$f" 2>&1 | tail -2; sleep 3; adb reboot; sleep 12; up || { echo "did not boot: $(sh_ getprop sys.boot_completed) $(sh_ getprop init.svc.zygote)"; timeout 20 adb logcat -d -b crash,system,main | grep -iE "FATAL|AndroidRuntime|apexd|tethering|Connectivity" | grep -vi egl | tail -50; break; }; sleep 15
  echo "module now: $(ver)"; probe "$1"
done
exit 0
