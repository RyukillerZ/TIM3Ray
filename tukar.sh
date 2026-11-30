#!/bin/sh
# ======================================================================
#  tukar.sh  -  Xiaomi AX9000 / Passwall 4.66  -  2 MODE SAHAJA
#  Dikemaskini: 30 Nov 2026
#
#   tukar.sh status     papar mode + versi xray + fragment   (tiada ubah)
#   tukar.sh asal       Passwall 4.66 vanilla + xray 1.7.2 (ROM)
#   tukar.sh xraytim3   Passwall patch (HTTPUpgrade + fragment + import)
#                       + xray TIM3 26.11.9 (payload [crlf]/[split])
#
#  Kedua-dua mode TIADA reboot.
#  Fail asal   : /root/pw-baseline/  (JANGAN usik)
#  Fail tim3   : /root/pw-tim3/
# ======================================================================

B=/root/pw-baseline
T=/root/pw-tim3
F1=/usr/lib/lua/luci/passwall/util_xray.lua
F2=/usr/lib/lua/luci/model/cbi/passwall/client/node_config.lua
F3=/usr/lib/lua/luci/view/passwall/node_list/link_share_man.htm
F4=/usr/share/passwall/subscribe.lua
CFG=/etc/config/passwall
XR=/usr/bin/xray
ROMXR=/rom/usr/bin/xray

say()  { echo "[tukar] $*"; }
mati() { echo "[tukar] RALAT: $*"; exit 1; }

# sama fail? (guna md5sum - sentiasa ada dalam busybox OpenWrt)
sama() {
  [ -f "$1" ] && [ -f "$2" ] || return 1
  [ "$(md5sum < "$1")" = "$(md5sum < "$2")" ]
}

# letak fail dengan selamat: salin ke .tmp dulu, baru rename
letak() {
  cp "$1" "$2.tmp" || { rm -f "$2.tmp"; return 1; }
  mv -f "$2.tmp" "$2"
}

mode_lua() {
  if sama "$F1" "$T/util_xray.lua"; then echo TIM3
  elif sama "$F1" "$B/util_xray.lua.466"; then echo ASAL
  else echo LAIN
  fi
}

mode_bin() {
  if sama "$XR" "$T/xray-tim3"; then echo TIM3
  elif sama "$XR" "$ROMXR"; then echo ASAL
  else echo LAIN
  fi
}

bersih_cache() {
  rm -f /tmp/luci-indexcache* 2>/dev/null
  rm -rf /tmp/luci-modulecache 2>/dev/null
}

pasang_xray() {   # $1 = sumber binary (passwall dah stop)
  rm -f "$XR"
  if ! cp "$1" "$XR"; then
    say "Gagal salin binary (ruang penuh?). Pulihkan xray 1.7.2 dari ROM."
    rm -f "$XR"; cp "$ROMXR" "$XR"; chmod 755 "$XR"
    return 1
  fi
  chmod 755 "$XR"
}

do_status() {
  L=$(mode_lua); X=$(mode_bin)
  if   [ "$L" = TIM3 ] && [ "$X" = TIM3 ]; then M=XRAYTIM3
  elif [ "$L" = ASAL ] && [ "$X" = ASAL ]; then M=ASAL
  else M="TAK KONSISTEN (lua=$L, binary=$X)"
  fi
  echo "=============================================="
  echo " MODE     : $M"
  echo " xray     : $($XR version 2>/dev/null | head -1)"
  if [ -f /root/frag.on ]; then FR=ON; else FR=OFF; fi
  if [ "$L" = TIM3 ]; then
    echo " fragment : marker $FR"
  else
    echo " fragment : marker $FR (tiada kesan dalam mode ini)"
  fi
  if ps w | grep '[x]ray' | grep -v tukar | grep -q .; then PS=jalan; else PS="TIDAK jalan"; fi
  echo " xray proc: $PS"
  echo "=============================================="
}

do_asal() {
  for f in util_xray.lua.466 node_config.lua.466 link_share_man.htm.466 subscribe.lua.466 passwall.uci; do
    [ -f "$B/$f" ] || mati "Tiada $B/$f - batal, tiada apa diubah."
  done
  [ -f "$ROMXR" ] || mati "Tiada $ROMXR - batal."

  # simpan config node tim3 dulu supaya edit dalam mode tim3 tak hilang
  if [ "$(mode_lua)" = TIM3 ]; then
    cp "$CFG" "$T/passwall.uci" && say "Config tim3 disimpan -> $T/passwall.uci"
  fi

  say "Tukar ke ASAL (4.66 vanilla + xray 1.7.2)..."
  /etc/init.d/passwall stop >/dev/null 2>&1
  letak "$B/util_xray.lua.466"      "$F1" || mati "gagal $F1"
  letak "$B/node_config.lua.466"    "$F2" || mati "gagal $F2"
  letak "$B/link_share_man.htm.466" "$F3" || mati "gagal $F3"
  letak "$B/subscribe.lua.466"      "$F4" || mati "gagal $F4"
  letak "$B/passwall.uci"           "$CFG" || mati "gagal $CFG"
  pasang_xray "$ROMXR"
  bersih_cache
  /etc/init.d/passwall start >/dev/null 2>&1
  say "Siap. Tunggu 15-20 saat sebelum uji."
  do_status
}

do_tim3() {
  for f in xray-tim3 util_xray.lua node_config.lua link_share_man.htm subscribe.lua passwall.uci; do
    [ -f "$T/$f" ] || mati "Tiada $T/$f - batal, tiada apa diubah."
  done
  "$T/xray-tim3" version 2>/dev/null | grep -q '^Xray' || mati "$T/xray-tim3 tak boleh jalan - batal."

  SUDAH=0; [ "$(mode_lua)" = TIM3 ] && SUDAH=1

  say "Tukar ke XRAYTIM3 (patch + xray TIM3)..."
  /etc/init.d/passwall stop >/dev/null 2>&1
  letak "$T/util_xray.lua"      "$F1" || mati "gagal $F1"
  letak "$T/node_config.lua"    "$F2" || mati "gagal $F2"
  letak "$T/link_share_man.htm" "$F3" || mati "gagal $F3"
  letak "$T/subscribe.lua"      "$F4" || mati "gagal $F4"
  if [ "$SUDAH" = 1 ]; then
    say "Sudah mode tim3 - config node sekarang dikekalkan."
  else
    letak "$T/passwall.uci" "$CFG" || mati "gagal $CFG"
  fi
  pasang_xray "$T/xray-tim3" || mati "binary TIM3 gagal dipasang (xray 1.7.2 dipulihkan)."
  bersih_cache
  /etc/init.d/passwall start >/dev/null 2>&1
  say "Siap. Tunggu 15-20 saat sebelum uji."
  do_status
}

case "$1" in
  status)   do_status ;;
  asal)     do_asal ;;
  xraytim3) do_tim3 ;;
  *) echo "Guna: $0 {status|asal|xraytim3}"; exit 1 ;;
esac
