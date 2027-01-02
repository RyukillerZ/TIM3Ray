#!/bin/bash
# Ordinary internet, TIM3Ray's VPN off. Tailscale alone: both directions; the change-over when TIM3Ray connects; and the phone driven from another device.
set -u; R=$PWD; APK=$R/tail.apk; TIM=$(find $R/apk -name '*.apk' | head -1); . core/tailnet-lab/common.sh
U=11111111-2222-4333-8444-555555555555; PUB=93.184.215.15; PKG=$("$(ls "$ANDROID_HOME"/build-tools/*/aapt2 | tail -1)" dump packagename "$TIM")
s(){ timeout 40 adb shell "$@" 2>&1 | tr -d '\r'; }; now(){ date +%s%N | cut -c1-13; }
ok(){ echo "$([ "$2" = "$3" ] && echo PASS || echo FAIL) $1${4:+ | $4}$([ "$2" = "$3" ] || echo " (got: $2)")"; }
echo "=== Android $(s getprop ro.build.version.release) API $(s getprop ro.build.version.sdk), $PKG"
sudo ip addr add $PUB/32 dev lo; openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=lab" -addext "subjectAltName=IP:$PUB" -keyout t.key -out t.crt 2>/dev/null; cat t.key t.crt > t.pem; which socat >/dev/null || sudo apt-get install -y -q socat >/dev/null 2>&1
sudo socat OPENSSL-LISTEN:443,bind=$PUB,cert=$W/t.pem,verify=0,fork,reuseaddr TCP:127.0.0.1:8080 2>/dev/null &
cat /etc/ssl/certs/ca-certificates.crt t.crt > ca.pem; export SSL_CERT_FILE=$W/ca.pem; CTL=https://$PUB; head_up $CTL; node pc 41002 "" $CTL
echo '{"log":{"loglevel":"info"},"inbounds":[{"listen":"0.0.0.0","port":18801,"protocol":"vless","settings":{"clients":[{"id":"'$U'"}],"decryption":"none"}}],"outbounds":[{"protocol":"freedom"}]}' > srv.json
$R/xs/xray run -c srv.json > srv.log 2>&1 & sleep 2
adb install -r "$TIM" | tail -1; adb install -r "$APK" | tail -1; s appops set $PKG ACTIVATE_VPN allow; s pm grant $PKG android.permission.POST_NOTIFICATIONS
health(){ echo -e "GET /health HTTP/1.0\r\n\r" | timeout 12 adb shell "toybox nc -w 6 $PUB 8080" 2>/dev/null | head -1 | tr -d '\r' | grep -c "200"; }
up(){ s logcat -c; T0=$(now); s am start-foreground-service -n probe.tail/.S --es control $CTL --es key "$K" --es ca "$(base64 -w0 t.crt)" ${1:+--es $1} >/dev/null; for i in $(seq 1 ${2:-50}); do sleep 1; G=$(s logcat -d -s TAILPROBE:I | grep -oE "TAILPROBE: (UP|FAILED).*" | head -1); [ -n "$G" ] && break; done; echo "  ${G:-no answer} after $((($(now)-T0)/1000)).$((($(now)-T0)%1000/100)) s"; }
down(){ s am stop-service -n probe.tail/.S >/dev/null; sleep 3; }
until_ask(){ local t=$(now) i; for i in $(seq 1 30); do [ "$(ask $A)" = "hello from inside the app" ] && { echo "$((($(now)-t)/1000))"; return; }; sleep 1; done; echo never; }
st(){ echo "$(s dumpsys power | grep -m1 -oE 'mWakefulness=\w+' | cut -d= -f2), locked $(s dumpsys window | grep -m1 -oE '(mShowingLockscreen|mDreamingLockscreen|isKeyguardShowing)=\w+' | cut -d= -f2)"; }
cat > h.sh <<'H'
#!/system/bin/sh
# a stand-in for TIM3Ray's helper (shell user): a picture of the screen, keys, taps and text, on this phone's own address only
read -r m u _; while read -r l; do [ "${#l}" -le 1 ] && break; done; printf 'HTTP/1.0 200 OK\r\n\r\n'
case $u in /shot) screencap -p;; /key/*) input keyevent ${u##*/}; echo ok;; /text/*) input text ${u##*/}; echo ok;; /swipe) input swipe 500 1500 500 300 200; echo ok;; /who) id -un;; esac
H
(python3 -m http.server 8123 --bind 127.0.0.1 >/dev/null 2>&1 &); PCIP=$(./tailscale --socket=$W/stpc.sock ip -4); s appops set probe.tail ACTIVATE_VPN allow
phone_get(){ echo -e "GET / HTTP/1.0\r\n\r" | timeout 15 adb shell "toybox nc -w 8 $1 $2" 2>/dev/null | head -1 | tr -d '\r' | grep -c 200; }
echo "--- 1. no VPN at all"; up "" 60; A=$(./tailscale --socket=$W/stpc.sock status | awk '/phoneapp/{print $1}' | tail -1); echo "  address $A"
ok "the other device reaches the phone" "$(ask $A)" "hello from inside the app" "$(./tailscale --socket=$W/stpc.sock ping -c 3 $A | tail -1)"; ok "an app on the phone cannot open the PC yet" "$(phone_get $PCIP 8123)" 0; down
echo "--- 2. no TIM3Ray, Tailscale holds the VPN slot for its own addresses only"; up "addr $A" 60
ok "an app on the phone opens the PC" "$(phone_get $PCIP 8123)" 1; ok "the PC reaches the phone" "$(./tailscale --socket=$W/stpc.sock ping -c 3 $A | grep -c pong | sed 's/[1-9]/1/')" 1; ok "ordinary internet goes past it" "$(s ip route get 1.1.1.1 uid 2000 | grep -oE 'dev \w+' | head -1 | grep -c tun)" 0 "$(s ip route get 1.1.1.1 uid 2000 | grep -oE 'dev \w+' | head -1)"; ok "ordinary internet works" "$(health)" 1
echo "--- 3. TIM3Ray connects meanwhile"; s logcat -c; T0=$(now); L="vless://$U@10.0.2.2:18801?security=none&encryption=none&type=tcp#lab"; E=$(python3 -c "import urllib.parse,sys;print(urllib.parse.quote(sys.argv[1],safe=''))" "$L")
s "am start -W -a android.intent.action.VIEW -d 'tim3ray://install-config?url=$E&connect=1' $PKG" | tail -1; for i in $(seq 1 30); do sleep 2; s logcat -d -s TAILPROBE:I | grep -q "TAILPROBE: UP" && break; done; s logcat -d -s TAILPROBE:I | grep -oE "(slot was taken|TAILPROBE: (UP|FAILED).*)" | sed 's/^/  /'
ok "reached again, now through TIM3Ray" "$([ "$(until_ask)" != never ] && echo 1)" 1 "$((($(now)-T0)/1000)) s after the tap, $(./tailscale --socket=$W/stpc.sock ping -c 2 $A | tail -1)"; ok "TIM3Ray works" "$(health)" 1; s am force-stop $PKG; down
echo "--- 4. the phone is driven: no VPN, PIN, screen off, deep Doze"; adb push h.sh /data/local/tmp/h.sh >/dev/null; (timeout 1500 adb shell "toybox nc -L -s 127.0.0.1 -p 7777 sh /data/local/tmp/h.sh" >/dev/null 2>&1 &) ; up "" 60
s locksettings set-pin 1234; s dumpsys battery unplug; s input keyevent SLEEP; sleep 3; s dumpsys deviceidle force-idle deep | tail -1; sleep 120
printf '#!/bin/sh\nexec %s/tailscale --socket=%s/stpc.sock nc %s $1\n' $W $W $A > px.sh; chmod +x px.sh; socat TCP-LISTEN:6001,fork,reuseaddr,bind=127.0.0.1 EXEC:"$W/px.sh 7777" & socat TCP-LISTEN:6000,fork,reuseaddr,bind=127.0.0.1 EXEC:"$W/px.sh 5577" &
sleep 2; g(){ curl -s -m 25 "http://127.0.0.1:6001$1"; }
echo "  before: $(st)"; ok "answers as the shell user, no debugging port open to the network" "$(g /who)" shell; g /key/WAKEUP; sleep 2; echo "  woken: $(st)"; g /swipe; sleep 2; g /text/1234; g /key/ENTER; sleep 4; echo "  PIN typed: $(st)"
ok "unlocked from the other device" "$(st)" "Awake, locked false"; T0=$(now); g /shot > shot.png; echo "  picture: $(file -b shot.png | cut -c1-40), $(stat -c %s shot.png) bytes in $(($(now)-T0)) ms"
echo "--- 5. a live picture with scrcpy, over Tailscale"; V=$(curl -fsSI https://github.com/Genymobile/scrcpy/releases/latest | tr -d '\r' | sed -n 's|^location:.*/tag/v||Ip'); mkdir -p sc; curl -fsSL "https://github.com/Genymobile/scrcpy/releases/download/v$V/scrcpy-linux-x86_64-v$V.tar.gz" | tar xz --strip-components=1 -C sc; echo "  scrcpy $V"
adb shell "su 0 sh -c 'setprop service.adb.tcp.port 5577; setprop ctl.restart adbd'"; sleep 10; timeout 40 adb connect 127.0.0.1:6000; r(){ timeout 40 adb -s 127.0.0.1:6000 shell "$@" 2>&1 | tr -d '\r'; }; r input keyevent WAKEUP; r am start -a android.settings.SETTINGS >/dev/null
(sleep 6; for i in 1 2 3 4 5 6 7 8; do r input swipe 500 1500 500 500 300; r input swipe 500 500 500 1500 300; done) & SDL_VIDEODRIVER=dummy timeout 90 sc/scrcpy -s 127.0.0.1:6000 --no-audio --no-playback --no-window --record=v.mp4 --time-limit=20 --max-size=1024 --video-bit-rate=2M 2>&1 | grep -vE "^\s*$" | tail -5
which ffprobe >/dev/null || sudo apt-get install -y -q ffmpeg >/dev/null 2>&1; echo "  video: $(ffprobe -v error -count_frames -select_streams v -show_entries stream=width,height,nb_read_frames:format=duration,size -of csv=p=0 v.mp4 | xargs)"
echo "--- 6. USB debugging off"; r getprop ro.build.version.release; timeout 20 adb -s 127.0.0.1:6000 shell "settings put global adb_enabled 0" ; sleep 12; echo "  the node in the app still answers: [$(ask $A)]; the helper: [$(g /who)]"
echo "=== CONTROL DONE"; sudo pkill socat; pkill xray; pkill -f http.server; pkill tailscaled; pkill -x hs; exit 0
