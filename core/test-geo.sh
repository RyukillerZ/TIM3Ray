#!/bin/bash
# Proves that every geo data reference TIM3Ray can put into a config loads from the files the APK ships.
# A missing or broken .dat stops the core at start ("failed to open geoip-only-cn-private.dat").
#
# usage: test-geo.sh <xray> <dir with the .dat files taken from the APK> <app assets dir with custom_routing_*>
set -u
XRAY=$(realpath "$1"); DAT=$(realpath "$2"); APPASSETS=$(realpath "$3")
W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
fail=0
for f in geoip.dat geosite.dat geoip-only-cn-private.dat; do
  if [ -s "$DAT/$f" ]; then printf 'present  %-28s %s bytes\n' "$f" "$(stat -c %s "$DAT/$f")"
  else echo "MISSING  $f"; fail=1; fi
done

python3 - "$APPASSETS" > "$W/cfg.json" <<'PY'
import json, glob, sys, os
ips, domains = set(), set()
for path in glob.glob(os.path.join(sys.argv[1], "custom_routing_*")):
    for rule in json.load(open(path, encoding="utf-8")):
        ips.update(x for x in rule.get("ip") or [] if x.startswith(("geoip:", "ext:")))
        domains.update(x for x in rule.get("domain") or [] if x.startswith(("geosite:", "ext:")))
# same substitution as CoreConfigManager.appendRoutingUserRule
swap = {"geoip:cn": "ext:geoip-only-cn-private.dat:cn", "geoip:private": "ext:geoip-only-cn-private.dat:private"}
ips = sorted({swap.get(x, x) for x in ips})
domains = sorted(domains | {"geosite:category-ads-all"})          # TIM3Ray adblock rule
rules = [{"type": "field", "inboundTag": ["socks"], "source": ["ext:geoip-only-cn-private.dat:!private"], "outboundTag": "block"}]  # hotspot guard
rules += [{"type": "field", "ip": [x], "outboundTag": "direct"} for x in ips]
rules += [{"type": "field", "domain": [x], "outboundTag": "block"} for x in domains]
sys.stderr.write("geo references checked: %s\n" % ", ".join(["ext:geoip-only-cn-private.dat:!private"] + ips + domains))
json.dump({"log": {"loglevel": "warning"},
           "inbounds": [{"tag": "socks", "listen": "127.0.0.1", "port": 18899, "protocol": "socks"}],
           "outbounds": [{"tag": "direct", "protocol": "freedom"}, {"tag": "block", "protocol": "blackhole"}],
           "routing": {"domainStrategy": "AsIs", "rules": rules}}, sys.stdout)
PY

out=$(XRAY_LOCATION_ASSET="$DAT" "$XRAY" run -test -c "$W/cfg.json" 2>&1)
if echo "$out" | grep -q "Configuration OK"; then echo "OK   core loads every geo reference from the shipped files"
else echo "FAIL core cannot load a geo reference:"; echo "$out" | tail -3; fail=1; fi

# control: without geoip-only-cn-private.dat the same config must be refused, otherwise this test proves nothing
mkdir "$W/broken"; cp "$DAT/geoip.dat" "$DAT/geosite.dat" "$W/broken/" 2>/dev/null
if XRAY_LOCATION_ASSET="$W/broken" "$XRAY" run -test -c "$W/cfg.json" 2>&1 | grep -q "failed to open geoip-only-cn-private.dat"; then
  echo "OK   control: config is refused when geoip-only-cn-private.dat is missing"
else echo "FAIL control: missing file was not detected"; fail=1; fi
[ $fail = 0 ] && echo "GEO TEST: ALL PASS" || { echo "GEO TEST: FAILED"; exit 1; }
