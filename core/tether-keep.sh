# Sourced by both hotspot tests: what becomes of a hotspot without devices. The caller gives K (kill a process)
# and P (an adb shell command as the shell user), and `settle` for when debugging went off with the hotspot.
# Emulators have no Wi-Fi hotspot, so Android's own timer cannot be seen to fire here; what it is set to can.
KEEP_ROOT=$(dirname "$(realpath "${BASH_SOURCE[0]}")")
keep_prepare(){ # a small program that reads Android's hotspot settings
  local j b; j=$ANDROID_HOME/platforms/$(ls "$ANDROID_HOME/platforms" | sort -V | tail -1)/android.jar; b=$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)
  mkdir -p cls; javac -nowarn -source 11 -target 11 -cp "$j" -d cls "$KEEP_ROOT/audit/Probe.java" 2>/dev/null; "$b/d8" --min-api 30 --lib "$j" --output . cls/Probe.class; python3 -c "import zipfile;zipfile.ZipFile('probe.jar','w').write('classes.dex')"
  adb push probe.jar /data/local/tmp/probe.jar >/dev/null; }
phone_timer(){ P "CLASSPATH=/data/local/tmp/probe.jar app_process / Probe state" 2>/dev/null | grep -oE "auto=(true|false)" | head -1 | cut -d= -f2; }
phone_timer_is(){ [ "$(phone_timer)" = "$1" ]; }
chosen(){ dump; python3 - "$1" <<'PY'
import sys, xml.etree.ElementTree as E
for n in E.parse("ui.xml").getroot().iter("node"):
    if n.get("checkable") == "true" and n.get("checked") == "true" and sys.argv[1] in [c.get("text") for c in n.iter("node")]: sys.exit(0)
sys.exit(1)
PY
}
bring(){ local i; for i in 1 2 3 4 5 6; do dump; python3 ui.py "$1" >/dev/null && return 0; adb shell input swipe 160 480 160 260 300; sleep 1; done; return 1; }
OFF10="Turn off after 10 minutes"; STAY="Keep on"; WHY="some bank apps do not open while the hotspot is on"
pick(){ open_screen; bring "$2" || bring "$1"; tap "$2"; sleep 1; }   # by the words below it: "Keep on" also begins other lines
pick_stay(){ pick "$STAY" "$WHY"; }; pick_off10(){ pick "$OFF10" "$OFF10"; }
keep_checks(){ # starts and ends with the hotspot off and the ten minutes chosen
  keep_prepare; adb shell setprop debug.tim3.tether.idle 20000
  echo "  Android's own hotspot timer before: $(phone_timer)"; check "its timer is on, as on a new phone" phone_timer_is true
  open_screen; bring "$WHY"; check "no device: ten minutes is what is chosen at first" chosen "$OFF10"; shot k1-choice
  pick_stay; check "no device: Keep on can be chosen" chosen "$STAY"
  open_screen; turn_on; check "Keep on: the hotspot comes on" wait_for 60 says "Direct ·"
  check "Keep on: Android's own timer is off meanwhile" phone_timer_is false
  sleep 50; check "Keep on: still on after the time is up, without a device" hotspot_on; open_screen; check "Keep on: the screen says so" says "0 devices"
  bring "$WHY"; check "Keep on: the choice is remembered" chosen "$STAY"; shot k2-kept
  pick_off10; check "ten minutes chosen while on: Android's timer is on again" wait_for 5 phone_timer_is true
  sleep 30; settle; check "ten minutes chosen while on: the time counts from now, then it is off" wait_for 30 off_clean
  open_screen; check "and the screen says why" wait_for 10 says "no device was connected"
  pick_stay; adb shell am force-stop $PKG; settle; open_screen; bring "$WHY"; check "Keep on: remembered after the app was closed" chosen "$STAY"
  open_screen; turn_on; wait_for 60 says "Direct ·"; check "Keep on: again the timer is off" phone_timer_is false
  K "$(helper_pid)"; sleep 5; settle; wait_for 40 off_clean; check "helper killed: Android's timer is given back" wait_for 20 phone_timer_is true
  open_screen; turn_on; check "Keep on: and it starts again" wait_for 60 says "Direct ·"; check "a device joins" join; open_screen
  turn_off; check "Keep on: off is clean" wait_for 30 off_clean; check "turned off by hand: Android's timer is given back" wait_for 10 phone_timer_is true
  # a user who switched Android's timer off gets that back, and the ten minutes still count meanwhile
  P "CLASSPATH=/data/local/tmp/probe.jar app_process / Probe set off" >/dev/null 2>&1; pick_off10
  open_screen; turn_on; wait_for 60 says "Direct ·"; check "timer off in the phone, ten minutes here: on meanwhile" phone_timer_is true
  sleep 15; settle; check "and the hotspot goes off in time" wait_for 30 off_clean; check "then off again, as the user had it" wait_for 10 phone_timer_is false
  P "CLASSPATH=/data/local/tmp/probe.jar app_process / Probe set on" >/dev/null 2>&1; adb shell setprop debug.tim3.tether.idle 600000
  [ $fail = 0 ] || adb logcat -d -s TIM3Hotspot | grep -iE "timer|ended|keep" | tail -12 | cut -c1-200; open_screen; }
