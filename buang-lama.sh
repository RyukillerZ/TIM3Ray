#!/bin/sh
# ======================================================================
#  buang-lama.sh  -  SEKALI GUNA, jalankan HANYA selepas kedua-dua mode
#  (asal & xraytim3) sudah diuji jalan.
#  Padam: xray 24.12.31, 25.1.30, 26.2.6-strx, snapshot latest,
#         lua frag-base, backup tukar.sh lama.
#  KEKAL: semua fail asal dalam /root/pw-baseline/ + /rom/usr/bin/xray
# ======================================================================

B=/root/pw-baseline
T=/root/pw-tim3

mati() { echo "[buang] RALAT: $*"; echo "[buang] Batal. Tiada apa dipadam."; exit 1; }

# 1. pastikan semua fail asal + tim3 ada SEBELUM padam apa-apa
for f in util_xray.lua.466 node_config.lua.466 link_share_man.htm.466 subscribe.lua.466 passwall.uci; do
  [ -f "$B/$f" ] || mati "fail asal hilang: $B/$f"
done
[ -f /rom/usr/bin/xray ] || mati "tiada /rom/usr/bin/xray"
for f in xray-tim3 util_xray.lua node_config.lua link_share_man.htm subscribe.lua passwall.uci; do
  [ -f "$T/$f" ] || mati "fail tim3 hilang: $T/$f"
done
grep -q 'xraytim3' /root/tukar.sh || mati "/root/tukar.sh masih versi lama"
M=$(/root/tukar.sh status | sed -n 's/^ MODE *: //p')
case "$M" in ASAL|XRAYTIM3) ;; *) mati "mode sekarang '$M' - mesti ASAL atau XRAYTIM3";; esac

echo "[buang] Mode sekarang: $M"
echo "[buang] Ruang SEBELUM: $(df -k /overlay | awk 'NR==2{print $4}') KB kosong"

# 2. padam yang lama sahaja (nama tetap, tiada wildcard)
for f in \
  "$B/xray-24.12.31" \
  "$B/xray-25.1.30" \
  "$B/xray-26.2.6-strx" \
  "$B/util_xray.lua.frag-base" \
  "$B/tukar.sh.bak-20261126" \
  "$B/overlay-latest.tgz" \
  "$T/tukar.sh.lama"
do
  if [ -e "$f" ]; then rm -f "$f" && echo "[buang] padam  $f"
  else echo "[buang] (tiada) $f"
  fi
done

echo "[buang] Ruang SELEPAS: $(df -k /overlay | awk 'NR==2{print $4}') KB kosong"
echo
echo "--- $B (asal, kekal) ---"; ls -l "$B"
echo "--- $T (tim3) ---";        ls -l "$T"
echo
/root/tukar.sh status
