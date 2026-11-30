#!/bin/sh
# ======================================================================
#  patch-frag.sh - pasang semula patch fragment (split) dalam
#  /root/pw-tim3/util_xray.lua (versi HTTPUpgrade, md5 80b627a0...)
#
#  3 edit (sama macam 25 Nov):
#   1. helper frag_on()            selepas baris 7  (local fs = api.fs)
#   2. dialerProxy = "fragment"    dalam sockopt gen_outbound (baris 133)
#   3. outbound freedom fragment   sebelum return baris 1188 (gen_config)
#                                  dan baris 1294 (gen_proto_config)
#  Fail sistem TIDAK diusik. Hanya fail dalam /root/pw-tim3/.
# ======================================================================

T=/root/pw-tim3
F=$T/util_xray.lua
N=$T/util_xray.lua.new
MD5_ASAS=80b627a05b913cd839b2972cce55d1cc

mati() { echo "[frag] RALAT: $*"; rm -f "$N"; echo "[frag] Batal. $F tak diubah."; exit 1; }

[ -f "$F" ] || mati "tiada $F"
M=$(md5sum < "$F" | cut -d' ' -f1)
if [ "$M" != "$MD5_ASAS" ]; then
  grep -q frag_on "$F" && { echo "[frag] Sudah dipatch sebelum ni. Tiada apa dibuat."; exit 0; }
  mati "md5 $F bukan versi HTTPUpgrade yang dijangka ($M)"
fi
echo "[frag] OK  md5 asas betul ($M)"

awk '
function trim(s) { gsub(/^[ \t]+|[ \t]+$/, "", s); return s }
{
  t = trim($0)
  if (NR == 7 && t == "local fs = api.fs") {
    print
    print "local function frag_on()"
    print "\treturn fs.access(\"/root/frag.on\") and true or false"
    print "end"
    hit++; next
  }
  if (NR == 133 && t == "mark = 255") {
    print "\t\t\t\t\tmark = 255,"
    print "\t\t\t\t\tdialerProxy = frag_on() and \"fragment\" or nil"
    hit++; next
  }
  if ((NR == 1188 || NR == 1294) && t == "return jsonc.stringify(config, 1)") {
    print "\t\tif frag_on() then"
    print "\t\t\ttable.insert(outbounds, {"
    print "\t\t\t\ttag = \"fragment\","
    print "\t\t\t\tprotocol = \"freedom\","
    print "\t\t\t\tsettings = { fragment = { packets = \"1-3\", length = \"4-6\", interval = \"1-3\" } },"
    print "\t\t\t\tstreamSettings = { sockopt = { mark = 255 } }"
    print "\t\t\t})"
    print "\t\tend"
    print
    hit++; next
  }
  print
}
END { if (hit != 4) exit 1 }
' "$F" > "$N" || mati "anchor tak jumpa semua (perlu 4)"
echo "[frag] OK  4 tempat dijumpai & dipatch"

lua -e "assert(loadfile('$N'))" 2>&1 || mati "syntax Lua rosak"
echo "[frag] OK  syntax Lua lulus (loadfile)"

C=$(grep -c frag_on "$N")
[ "$C" = 4 ] || mati "kiraan frag_on = $C (sepatutnya 4)"
echo "[frag] OK  frag_on muncul 4 kali"

mv -f "$N" "$F" || mati "gagal tulis $F"
echo "[frag] SIAP. md5 baru: $(md5sum < "$F" | cut -d' ' -f1)"
grep -n 'frag_on\|tag = "fragment"' "$F"
