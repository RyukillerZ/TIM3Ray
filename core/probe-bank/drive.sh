#!/system/bin/sh
# Runs as root outside adb's group, because adb goes away in the middle. Always restores adb at the end.
echo $$ > /sys/fs/cgroup/cgroup.procs 2>/dev/null
L=/data/local/tmp/bank.log; P=5577; : > $L
listen(){ ss -ltn 2>/dev/null | grep -E ":$P " | awk '{print $4}' | tr '\n' ' '; }
say(){ echo "$1 | adbd=$(pidof adbd || echo none) adb_enabled=$(settings get global adb_enabled) wifi_dbg=$(settings get global adb_wifi_enabled) dev=$(settings get global development_settings_enabled) port$P=[$(listen)] tcp.port=$(getprop service.adb.tcp.port) wifi=$(cmd wifi status 2>/dev/null | head -1)" >> $L; }
app(){ am broadcast -a probe.bank.DO -n probe.bank/.R1 --es tag "$T" "$@" >/dev/null 2>&1; sleep ${W:-5}; logcat -d -s BANKPROBE:I | grep -F "[$T]" | tail -1 | sed 's/^.*BANKPROBE: /    /' >> $L; }
say "start"
T=1a; app --es key adb_wifi_enabled --ei value 1; say "1. app turns Wireless debugging ON (Wi-Fi on)"
T=1b; app --es key adb_wifi_enabled --ei value 0; say "   app turns it off"
T=1c; app --es key adb_enabled --ei value 0; say "2. app turns USB debugging OFF"
T=1d; app --es key adb_enabled --ei value 1; say "   app turns USB debugging ON"
setprop service.adb.tcp.port $P; setprop ctl.restart adbd; sleep 5; say "3. adb moved to TCP port (what tcpip: does)"
T=3a; app --ei port $P
sh -c 'exec sleep 77777' & V=$!
svc wifi disable; sleep 5; say "4. Wi-Fi off"
T=4a; app --es key adb_enabled --ei value 0; say "   app turns USB debugging OFF"; T=4b; app --ei port $P
T=4c; app --es key adb_enabled --ei value 1; say "   app turns USB debugging ON, still no Wi-Fi"; T=4d; app --ei port $P
T=5a; app --es key development_settings_enabled --ei value 0; say "5. app hides Developer options, USB debugging on"; T=5b; app --ei port $P
T=5c; app --es key adb_enabled --ei value 0; say "   and USB debugging off = what a bank app sees"
T=5d; app --es key development_settings_enabled --ei value 1; T=5e; app --es key adb_enabled --ei value 1; say "   both back on by the app"; T=5f; app --ei port $P
setprop service.adb.tcp.port 0; setprop ctl.restart adbd; sleep 5; say "6. port closed again (what usb: does)"; T=6a; app --ei port $P
T=6b; app --es key adb_enabled --ei value 0; T=6c; app --es key adb_enabled --ei value 1; say "   after off/on the port stays closed"
svc wifi enable; settings put global development_settings_enabled 1; settings put global adb_enabled 1; setprop service.adb.tcp.port ""; sleep 3
kill $V; say "end"; echo done >> $L
