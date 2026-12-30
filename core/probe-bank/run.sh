#!/bin/bash
# Can the shell user make adbd listen on the phone itself only (loopback), instead of on every network?
set -u; s(){ timeout 40 adb shell "$@" 2>&1 | tr -d '\r'; }
back(){ sleep 6; timeout 20 adb reconnect offline >/dev/null 2>&1; timeout 90 adb wait-for-device; sleep 2; }
listen(){ s "ss -ltn 2>/dev/null || netstat -ltn" | grep -E ":(5555|5577|5578) " | awk '{print $4}' | tr '\n' ' '; }
echo "=== Android $(s getprop ro.build.version.release) API $(s getprop ro.build.version.sdk) $(s getprop ro.build.type) secure=$(s getprop ro.adb.secure) $(s id | cut -c1-60) $(s getenforce)"
echo "context: tcp.port=$(s getprop -Z service.adb.tcp.port) listen_addrs=$(s getprop -Z service.adb.listen_addrs)"
echo "before: listen=[$(listen)]"
echo "set: $(s 'setprop service.adb.listen_addrs tcp:localhost:5577,tcp:5555; echo rc=$?') -> [$(s getprop service.adb.listen_addrs)]"
timeout 20 adb tcpip 5577; back
echo "after a restart by tcpip: listen=[$(listen)] tcp.port=$(s getprop service.adb.tcp.port)"
echo "loopback answers: $(s 'printf CNXN | nc -w 2 127.0.0.1 5577 >/dev/null; echo rc=$?')"
echo "--- the Wi-Fi hotspot of this emulator"
s cmd wifi status | head -3; s "cmd wifi start-softap TIM3TEST wpa2 tim3test99" | tail -3; sleep 8; s ip -o -4 addr | grep -v ' lo ' ; s dumpsys tethering | grep -iE "wlan|ap_|TetheredState|Upstream" | head -8; s cmd wifi stop-softap | tail -1
echo "=== PROBE DONE"
