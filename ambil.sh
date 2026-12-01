#!/bin/sh
# ambil.sh - muat turun xray-tim3 (arm64) + tukar.sh dari branch ax9000,
# semak SHA256, simpan ke /root/pw-tim3/. Tak sentuh Passwall / /usr/bin/xray.
# Guna:  sh ambil.sh          (lepas tu: /root/tukar.sh xraytim3)
set -e
BASE=https://raw.githubusercontent.com/RyukillerZ/TIM3Ray/ax9000
T=/root/pw-tim3
mkdir -p "$T"
echo "Ruang overlay: $(df -h /overlay | tail -1)"
wget -O /tmp/SHA256SUMS.tim3 "$BASE/SHA256SUMS"
for f in xray-tim3 tukar.sh; do
  wget -O "/tmp/$f.part" "$BASE/$f"
  want=$(awk -v f="$f" '$2==f{print $1}' /tmp/SHA256SUMS.tim3)
  got=$(sha256sum "/tmp/$f.part" | awk '{print $1}')
  if [ -z "$want" ] || [ "$want" != "$got" ]; then
    echo "GAGAL: SHA256 $f tak sama, fail dibuang"
    rm -f "/tmp/$f.part"
    exit 1
  fi
done
cp /tmp/xray-tim3.part "$T/xray-tim3.tmp" && mv -f "$T/xray-tim3.tmp" "$T/xray-tim3"
cp /tmp/tukar.sh.part /root/tukar.sh.tmp && mv -f /root/tukar.sh.tmp /root/tukar.sh
chmod 755 "$T/xray-tim3" /root/tukar.sh
rm -f /tmp/xray-tim3.part /tmp/tukar.sh.part
echo "OK: $T/xray-tim3 dan /root/tukar.sh"
"$T/xray-tim3" version | head -1
