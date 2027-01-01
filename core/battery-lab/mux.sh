# Sourced by the tests: runs the app with Mux on, as the "Battery saver" under study would.
# MUX=saver  TIM3Ray's own Battery saver is on; before it existed: MUX=dns  only DNS and other UDP share
# connections, MUX=full  everything does. Needs $PKG and `su 0`.
# The settings are written into the app's own store (MMKV: entries are appended, the last one counts).
mux_root(){ command adb shell "su 0 sh -c $(printf '%q' "$*")"; }
mux_prepare(){
  local d=/data/data/$PKG/files/mmkv; MUX_DIR=$(mktemp -d)
  command adb shell am start -W -n "$PKG/com.v2ray.ang.ui.main.MainActivity" >/dev/null 2>&1; sleep 7; command adb shell am force-stop "$PKG"; sleep 1
  command adb exec-out "su 0 cat $d/SETTING" > "$MUX_DIR/SETTING"; command adb exec-out "su 0 cat $d/SETTING.crc" > "$MUX_DIR/SETTING.crc"
  python3 - "$MUX_DIR" "$MUX" <<'PY' || { echo "FAIL mux: the settings could not be written"; return 1; }
import struct, sys, zlib
d, mode = sys.argv[1:3]; f = open(d + "/SETTING", "rb").read(); m = bytearray(open(d + "/SETTING.crc", "rb").read())
size = struct.unpack("<I", f[:4])[0]; data = f[4:4 + size]
assert size > 8 and zlib.crc32(data) == struct.unpack("<I", m[:4])[0], ("unexpected store", size, len(f))
def var(n):
    o = b""
    while n > 127: o += bytes([n & 127 | 128]); n >>= 7
    return o + bytes([n])
text = lambda s: var(len(s)) + s.encode()
new = {"pref_mux_enabled": b"\1", "pref_mux_concurrency": text("-1" if mode == "dns" else "8"), "pref_mux_xudp_concurrency": text("8"),
       "pref_mux_xudp_quic": text("skip" if mode == "dns" else "reject")}
if mode == "saver": new = {"pref_tim3_battery_saver": b"\1"}
add = b"".join(text(k) + var(len(v)) + v for k, v in new.items())
def save(name, data):
    out = struct.pack("<I", len(data)) + data; out += b"\0" * (max(len(f), (len(out) + 4095) // 4096 * 4096) - len(out))
    c = bytearray(m); c[0:4] = struct.pack("<I", zlib.crc32(data)); c[28:32] = struct.pack("<I", len(data))
    open(d + "/" + name, "wb").write(out); open(d + "/" + name + ".crc", "wb").write(c)
# "clean": only these four, for after the app's data is cleared: the rest would say that the first start already happened
save("clean", data[:4] + add); data += add; save("SETTING", data); print("mux settings:", mode, "store version", struct.unpack("<I", m[4:8])[0], "bytes", size, "->", len(data))
PY
  mux_push SETTING; mux_apply; mux_push clean; }
mux_push(){ command adb push "$MUX_DIR/$1" /data/local/tmp/mux.set >/dev/null; command adb push "$MUX_DIR/$1.crc" /data/local/tmp/mux.crc >/dev/null; }
mux_apply(){ # also after the app's data was cleared
  mux_root "D=/data/data/$PKG; U=\$(stat -c %u \$D); C=\$(stat -c %C \$D); mkdir -p \$D/files/mmkv; cp /data/local/tmp/mux.set \$D/files/mmkv/SETTING; cp /data/local/tmp/mux.crc \$D/files/mmkv/SETTING.crc; chown -R \$U:\$U \$D/files; chmod -R u+rwX,go-rwx \$D/files; chcon -R \$C \$D/files"; }
