# ax9000 branch

Fail untuk router Xiaomi AX9000 (OpenWrt, Passwall 4.66). Branch ni berasingan dari kod app TIM3Ray.

- `xray-tim3`: Xray 26.11.9 arm64 (core TIM3Ray, ada payload [crlf]/[split])
- `tukar.sh`: tukar mode `asal` / `xraytim3`
- `SHA256SUMS`: semakan
- `ambil.sh`: muat turun `xray-tim3` + `tukar.sh`, semak SHA256, simpan ke `/root/pw-tim3/` dan `/root/tukar.sh`. Tak sentuh Passwall.

## Pasang dari Termius (baris pendek)

```sh
cd /tmp
wget -O ambil.sh https://raw.githubusercontent.com/RyukillerZ/TIM3Ray/ax9000/ambil.sh
sh ambil.sh
/root/tukar.sh xraytim3
```

`xray-tim3` sama dengan aset `xray-tim3-linux-arm64` di release `test-1.0.12-router` (SHA-256 f6252ca9…bb4).
Diuji di CI bawah qemu aarch64 (`run -test` kedua-dua node, `core/test-strx.sh`). Belum diuji di router sebenar.
