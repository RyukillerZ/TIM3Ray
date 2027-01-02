#!/bin/bash
# An app holds a Tailscale node by itself. The phone is locked with a PIN, its screen off and put in deep Doze: can another device still reach and drive it?
set -u; APK=$PWD/tail.apk; . core/tailnet-lab/common.sh
s(){ timeout 40 adb -s emulator-5554 shell "$@" 2>&1 | tr -d '\r'; }
Q=s; st(){ echo "screen $($Q dumpsys power | grep -m1 -oE 'mWakefulness=\w+' | cut -d= -f2), locked $($Q dumpsys window | grep -m1 -oE '(mShowingLockscreen|mDreamingLockscreen|isKeyguardShowing)=\w+' | cut -d= -f2), doze $($Q dumpsys deviceidle get deep)/$($Q dumpsys deviceidle get light)"; }
echo "=== Android $(s getprop ro.build.version.release) API $(s getprop ro.build.version.sdk)"
head_up http://10.0.2.2:8080; node pc 41002 "" http://127.0.0.1:8080
adb install -r "$APK" | tail -1; s am start-foreground-service -n probe.tail/.S --es control http://10.0.2.2:8080 --es key "$K" | tail -1
for i in $(seq 1 30); do sleep 4; s logcat -d -s TAILPROBE:I | grep -qE "TAILPROBE: (UP|FAILED)" && break; done
s logcat -d -s TAILPROBE:I | grep -E "TAILPROBE: (links|UP|FAILED|ended)" | sed 's/^.*TAILPROBE: /  /' | tail -4
A=$(./tailscale --socket=$W/stpc.sock status | awk '/phoneapp/{print $1}'); ./tailscale --socket=$W/stpc.sock status; echo "the phone's app is $A; VPN slot used: $(s dumpsys connectivity | grep -c 'VPN CONNECTED')"
[ -n "$A" ] || { s logcat -d -s TAILPROBE:I | grep -v "\[v" | tail -60 | cut -c1-220; exit 1; }
echo "screen on: $(ask $A) | $(st)"; ./tailscale --socket=$W/stpc.sock ping -c 3 $A | tail -1
s locksettings set-pin 1234; s dumpsys battery unplug >/dev/null; s input keyevent SLEEP; sleep 5; s dumpsys deviceidle force-idle deep | tail -1
for m in 1 4 10; do sleep $((m*60)); echo "after $m more min: $(st) | $(ask $A)"; done
echo "battery list: $(s dumpsys deviceidle whitelist | grep -c probe.tail)"
echo "--- now only through Tailscale"
(sleep 1; timeout 20 adb -s emulator-5554 shell "su 0 sh -c 'setprop service.adb.tcp.port 5577; setprop ctl.restart adbd'") ; sleep 10
cat > px.sh <<X
#!/bin/sh
exec $W/tailscale --socket=$W/stpc.sock nc $A 5577
X
chmod +x px.sh; which socat >/dev/null || (sudo apt-get install -y -q socat >/dev/null 2>&1); socat TCP-LISTEN:6000,fork,reuseaddr,bind=127.0.0.1 EXEC:$W/px.sh & sleep 2
r(){ timeout 40 adb -s 127.0.0.1:6000 shell "$@" 2>&1 | tr -d '\r'; }
Q=r; timeout 40 adb connect 127.0.0.1:6000; sleep 2; echo "  reached: $(r getprop ro.build.version.release) | $(st)"
r input keyevent WAKEUP; sleep 3; echo "  woken: $(st)"
r input keyevent MENU; r input swipe 500 1500 500 300 200; sleep 2; r input text 1234; r input keyevent ENTER; sleep 4; echo "  PIN typed: $(st)"
r am start -a android.settings.SETTINGS >/dev/null; sleep 4; echo "  opened: $(r dumpsys activity activities | grep -m1 -oE 'ResumedActivity.*' | cut -c1-110)"
r screencap -p /data/local/tmp/s.png; timeout 60 adb -s 127.0.0.1:6000 pull /data/local/tmp/s.png $W/s.png | tail -1
r input keyevent SLEEP; echo "--- the phone restarts"; r reboot; sleep 90; adb disconnect >/dev/null; adb kill-server; adb start-server >/dev/null 2>&1; Q=s; for i in $(seq 1 30); do [ "$(s getprop sys.boot_completed)" = 1 ] && break; sleep 5; done; sleep 40
echo "  restarted, nobody has typed the PIN: boot=$(s getprop sys.boot_completed) $(st) | answer from the app: [$(ask $A)] adb port=[$(s getprop service.adb.tcp.port)]"
echo "=== TAILNET PHONE DONE"; pkill socat; pkill tailscaled; pkill -x hs; exit 0
