# TIM3Ray

TIM3Ray is a rebrand of [v2rayNG](https://github.com/2dust/v2rayNG) (GPL-3.0). It keeps the same Xray core and adds one-tap connect links, built-in ad blocking and battery-friendly defaults.

## Changes from upstream v2rayNG 2.4.0

| Area | Change | File |
|---|---|---|
| Identity | `applicationId` `my.tim3.ray`, name "TIM3Ray", APK `TIM3Ray_<ver>_<abi>.apk`. Installs alongside v2rayNG without conflicts. | `app/build.gradle.kts`, `res/values/strings.xml` |
| Xray detection | `Utils.isXray()` returns true. Upstream checked the package name, which the rebrand changes. | `util/Utils.kt` |
| Size and speed | R8 minify and resource shrinking on (upstream release builds ship unminified). Phone ABIs only (arm64-v8a, armeabi-v7a). English resources only. | `app/build.gradle.kts`, `app/proguard-rules.pro` |
| Ad blocking | Setting "Block ads" (on by default) adds a `geosite:category-ads-all → block` rule before the user's rules. | `core/CoreConfigManager.kt`, `ui/settings/SettingsActivity.kt` |
| Defaults | Core log level `error` on fresh installs. Dark theme by default with true-black (#000000) surfaces. Material You dynamic colour off, so the brand colour shows. | `handler/SettingsManager.kt`, `ui/compose/Theme.kt` |
| One-tap links | `tim3ray://install-sub?url=…&connect=1` imports the link, selects its first server and starts the VPN. Upstream opened the main screen before the import had finished. | `ui/UrlSchemeActivity.kt`, `ui/main/MainActivity.kt` |
| In-app promo | Popup on the main screen showing the owner's current promo (image or GIF via Coil, title, text, link button, close button). Fetched from promo.json on the same Worker; shows only when active and not already dismissed; a new id reappears. Reports anonymous seen/close events so the owner sees how many installs saw it and pressed close. No core/other-function change. | `dto/PromoConfig.kt`, `handler/PromoManager.kt`, `handler/PromoDecision.kt`, `ui/main/PromoDialog.kt` |
| Install counter | Anonymous daily ping to a Cloudflare Worker (AppConfig.TIM3_STATS_URL = api.tim3.org/hit) carrying only a random per-install id (MMKV), app version and ABI — no personal data, no IP stored, no "online" tracking. WorkManager daily, network-constrained. Owner reads the unique-install count at /count?token=. | `handler/StatsPinger.kt`, `handler/StatsPing.kt` |
| Hotspot widget | A second 1x1 home-screen widget, "TIM3Ray Hotspot", next to the VPN widget (which is unchanged). One tap turns hotspot sharing on, and connects the VPN if it is off; another tap turns sharing off. A running VPN restarts so the proxy moves on or off the hotspot address. It cannot switch Android's own Wi-Fi hotspot on (system apps only). | `receiver/HotspotWidgetProvider.kt`, `receiver/HotspotWidgetLogic.kt` |
| Hotspot mode | Menu → Hotspot mode shares the VPN with devices on the phone's hotspot through the local proxy (one port for HTTP and SOCKS5 with UDP). Per address it shows a setup-page QR (Wi-Fi proxy / PAC) and an "All apps" QR holding a `socks://` server link for a VPN app on the other device (v2rayNG format for TIM3Ray/v2rayNG, plus a second QR in Shadowrocket's format `socks://base64(user:pass@host:port)?method=auto#name` for iPhone); serves the setup page and PAC file on proxy port + 1. Clients on non-private addresses are refused. | `ui/HotspotActivity.kt`, `handler/HotspotShareServer.kt`, `core/CoreConfigManager.kt` |
| Auto-reconnect | Setting "Auto-reconnect" (on by default). While the VPN is on, a watchdog sends one test request through the tunnel 5 s after the screen turns on, after the network comes back or switches, and every 3 min while the screen is on. Two misses in a row (with a network present) reload the core in place; a core that stopped after a failed reload is relaunched. Back-off 10 s → 5 min; with the screen off it only retries a failing tunnel, a bounded number of times. Decisions live in `ReconnectPolicy` (JVM-tested). | `core/ReconnectPolicy.kt`, `core/CoreServiceManager.kt`, `service/NetworkMonitor.kt` |
| Hidden notification | Setting "Hide VPN notification" posts the foreground notification on a second channel, "TIM3Ray (hidden)". The user switches that channel off once (a row links to Android's page and shows whether it is done); then only the system VPN key shows, and the speed poller stays off. Switching the option off posts on the normal channel again. IMPORTANCE_MIN is not used: Android docs say it makes the system post a louder background notice for a foreground service. | `handler/NotificationManager.kt`, `ui/settings/` |
| Router core | CI also builds the same patched core for linux-arm64 (`xray-tim3-linux-arm64` in the test release), runs it under qemu and passes `core/test-strx.sh` with it as the client. For OpenWrt routers such as the Xiaomi AX9000. | `.github/workflows/tim3ray.yml` |
| Upstream links | Promotion menu hidden. Update check, source and support links read from `Brand.kt`. | `Brand.kt`, `AppConfig.kt`, `ui/main/MainDrawer.kt` |
| strx payload (httpupgrade) | strx carries its payload in the standard `type=httpupgrade` node's `path` field: when the path contains `[crlf]` it is a raw HTTP-request template (placeholders `[host] [path] [crlf]`, `[split]` separates complete requests). The patched dialer reproduces strx byte-for-byte: it splits on `[split]` and, per fragment, writes the request and reads one response back — decoy fragments (no `Upgrade:`) get their body drained; the fragment with `Upgrade:` gets a fresh `Sec-WebSocket-Version`/`Key` injected before its blank line and its response is accepted on status `101` alone (no header check), matching strx. A normal path is unaffected. On a non-101 (the ws pre-step below) it drains and stops without error, matching strx. No separate network type or `strxSettings`; strx's device-lock DRM is NOT ported. | `core/patches/0002-strx-httpupgrade.patch` (incl. `dialer_strx_test.go`), `core/test-strx.sh` |
| strx payload (websocket) | strx also carries payload nodes as `type=ws` with the Host set to `strx-payload://<realhost>[/<path>]` and the payload template in the ws `path`. On the wire these nodes are NOT framed WebSocket: the payload's own upgrade request gets a `101` and the socket becomes a raw VLESS tunnel, exactly like httpupgrade (confirmed on-device — the node answers the decoy with 404 and the STRX upgrade request with 101). So the patched ws dialer detects the `strx-payload://` Host prefix, recovers the real host, runs the payload handshake via `httpupgrade.PayloadNetDial`, and returns the raw connection, bypassing gorilla's handshake and framing. Non-strx ws nodes are unaffected. | `core/patches/0003-strx-ws-payload.patch`, `httpupgrade.PayloadNetDial` + `dialer_strx_test.go` |

## Branding

| What | Where |
|---|---|
| GitHub repo, support link, promotion link | `V2rayNG/app/src/main/java/com/v2ray/ang/Brand.kt` |
| App name, notification channel name | `V2rayNG/app/src/main/res/values/strings.xml` (`app_name`, `notification_channel_service`) |
| Brand colour | `BrandAccent` in `ui/compose/Theme.kt` |
| Launcher icon | `res/mipmap-*/ic_launcher*.png` and `res/mipmap-anydpi-v26/`. In Android Studio, use *New → Image Asset* to regenerate every size from one 512×512 PNG. |
| Status-bar icon | `res/drawable/ic_stat_name.xml` (must be a single-colour vector) |

The package name `my.tim3.ray` must never change after customers have installed the app. A new package name installs as a separate app, and users would lose their saved servers.

## One-tap links for customers

App link format:

```
tim3ray://install-sub?url=<URL-encoded subscription URL>&connect=1#Name
tim3ray://install-config?url=<URL-encoded vless://… link>&connect=1
```

WhatsApp and Telegram make `https://` links tappable but often not custom schemes like `tim3ray://`. Host `docs/connect.html` on any HTTPS site (Cloudflare Pages, your NAS) and send customers:

```
https://YOUR-DOMAIN/connect.html?sub=<URL-encoded sub URL>&name=TIM3VPN
```

The page opens TIM3Ray and has a download button for customers who don't have the app yet. Set `APK_URL` inside the page first. The subscription URL appears in your web server's access log, so host the page somewhere you control.

## Hotspot mode

Android does not route hotspot traffic through a VPN app, and a normal app cannot change that without root. Hotspot mode shares the VPN as a proxy instead:

1. Connect the VPN, turn on the phone's hotspot, open Menu → Hotspot mode and switch on sharing.
2. On the other device, join the hotspot and scan the QR code (or open `http://<phone-ip>:10809/`).
3. Follow the page: iPhone, Windows and Mac use the PAC address (`http://<phone-ip>:10809/proxy.pac`); Android uses manual proxy `<phone-ip>` port `10808`.

The Wi-Fi proxy only covers apps that follow the system proxy (browsers and most apps). WhatsApp, Telegram, YouTube's QUIC path, calls and games use their own sockets or UDP and go straight out over the phone's mobile data, outside the VPN. For those, use **All apps** instead of the Wi-Fi proxy:

- Android: in TIM3Ray or v2rayNG, + → Import from QR code, scan the second code on the Hotspot screen, connect. The app's VPN captures every app and sends TCP and UDP to the phone's SOCKS5 port.
- iPhone/iPad: Shadowrocket scans the iPhone QR (Shadowrocket link format, as Xboard exports it). Other apps: a VPN app with SOCKS5 support (V2Box is free and uses Xray-core; Shadowrocket is paid and lists UDP relay for SOCKS5): add a SOCKS5 server with the phone's hotspot IP and port, UDP on.

The phone's SOCKS5 inbound already does UDP ASSOCIATE for LAN clients: with no `ip` set, Xray answers with the address the client connected to and opens the UDP relay there. Checked against the TIM3Ray core: TCP and UDP through a non-loopback address, directly and chained through a second core's SOCKS outbound, and a wrong password is refused.

If the VPN is off, devices that still have the proxy set lose internet until they turn the proxy off. To require a login, set a SOCKS username and password in Settings; the login is in the All-apps QR on the phone's screen, never on the setup page.

## Building (GitHub Actions)

This environment can't reach Google's Maven or the Android SDK, so the build runs on GitHub.

Without the signing secrets the workflow still builds, signed with a throwaway TEST key: fine for trying on your own phone, never for customers (a release build can't update it).

1. Create a signing key once and keep it safe. Losing it means customers can't update and have to uninstall first.
   ```
   keytool -genkeypair -v -keystore tim3ray.jks -alias tim3ray -keyalg RSA -keysize 4096 -validity 10000
   base64 -w0 tim3ray.jks > tim3ray.jks.b64
   ```
2. In the repo, go to Settings → Secrets and variables → Actions and add:
   `APP_KEYSTORE_BASE64` (contents of `tim3ray.jks.b64`), `APP_KEYSTORE_PASSWORD`, `APP_KEYSTORE_ALIAS` (`tim3ray`), `APP_KEY_PASSWORD`.
3. Push to `main` or `tim3ray`, or open Actions → *Build TIM3Ray* → *Run workflow*.
4. The *Verify APK* step prints the package name, debuggable flag, ad-list presence, dex size and signing certificate. The APKs are attached to the run as artifacts.

If a minified build crashes, run the workflow with `minify = false`. If the crash goes away, R8 caused it: send the stack trace and the `TIM3Ray-r8-mapping` artifact.

## Test checklist (on a phone)

- [ ] Install over nothing; the app opens in black theme.
- [ ] Open a `tim3ray://install-sub?...&connect=1` link: VPN permission prompt → connects without touching anything.
- [ ] Send the same link again while connected: no duplicate subscription, stays connected.
- [ ] Settings → Core → "Block ads" on: an ad-heavy website shows fewer ads. Turn it off: ads come back after reconnect.
- [ ] VMess, VLESS (Reality/Vision), Trojan, Shadowsocks, Hysteria2 and WireGuard profiles all connect.
- [ ] Hotspot mode: with VPN connected and hotspot on, the screen shows the hotspot address and a QR code.
- [ ] From an iPhone, a Windows laptop and an Android phone on the hotspot: follow the setup page, then check the public IP in a browser is the VPN's.
- [ ] All apps: an Android phone on the hotspot imports the second QR in TIM3Ray and connects; WhatsApp call, Telegram and YouTube work, and the public IP is the VPN's.
- [ ] All apps on iPhone (V2Box or Shadowrocket, SOCKS5, UDP on): WhatsApp, Telegram and YouTube work.
- [ ] Turn sharing off: the other devices can no longer reach port 10808.
- [ ] Battery: `adb shell dumpsys batterystats --reset`, use for a few hours, then `adb shell dumpsys batterystats my.tim3.ray`.

## Licence

GPL-3.0, same as v2rayNG. Anyone who receives the APK is entitled to the source. Keep this repository public, or send the source on request, and keep the upstream copyright notices.
