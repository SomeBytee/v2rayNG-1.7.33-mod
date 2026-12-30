# v2rayNG 1.7.33 Mod — roadmap

Personal modified v2rayNG based strictly on upstream **1.7.33**
(2dust/v2rayNG, commit `09d854dc`, GPL-3.0 — see LICENSE).
Package `com.v2ray.ang.mod1733`, label **v2rayNG 1.7.33 Mod**,
installs alongside the original app and the 1.9.39 Mod app.

The 1.7.33 UI, connect and ping behaviour is frozen as-is;
features are added in staged Mods, one aspect at a time.

- **Mod1**: renamed alongside package, CI (frozen workflow
  shells + editable `.github/ci/config.env` and `.github/scripts/`),
  Xray core swapped to AndroidLibXrayLite v25.3.6 (same generation
  as the 1.9.39 Mod line, accepts allowInsecure) with only the
  minimal API adaptations (`initV2Env`/`measureDelay`/
  `measureOutboundDelay` gained a second argument). No new
  protocols yet — Mod1 proves install + stock configs + ping feel.
- **Mod2**: ping fix + Reality/XHTTP/HTTPUpgrade + mux +
  allowInsecure default ON.
  - Ping: Mod1 showed 300-400 ms vs ~120 ms in the old build
    because Mod1 supplied an HTTPS delay-test URL to the new core
    (+2 tunnel RTTs); the old build had no mux/ping mod, its core
    measured plain HTTP. Mod2 ports the 1.9.39 Mod8 warm pool:
    plain-HTTP racers cp.cloudflare.com + www.gstatic.com/
    generate_204 through a dedicated loopback ping inbound
    (sniffing off, first routing rule to proxy), prewarm on
    connect, keep-warm, fresh request per tap, plain "Testing...",
    tap queues one rerun, ~3 s fail-fast, 6 s lease/watchdog.
    Custom delay-test URL respected as single endpoint. Fallback
    and group real-delay use plain http://cp.cloudflare.com/.
    Group best-of-3 is NOT in Mod2.
  - Built-in mux ON by default for eligible VMess/VLESS
    (concurrency 32, xudpConcurrency 16, xudpProxyUDP443 reject),
    Settings toggle + concurrency settings, per-profile
    Follow/On/Off. Hard guardrails: Reality or Vision flow ->
    mux null; XHTTP -> off (XMUX); grpc/h2/http -> XUDP only;
    non-VMess/VLESS off. Per-connect log line `mod1733: mux ...`.
  - Reality end-to-end (manual form, QR/clipboard/subscription
    import, share/export): realitySettings has only
    serverName/fingerprint/publicKey/shortId/spiderX;
    allowInsecure/alpn never emitted inside it; fingerprint
    defaults to chrome; named validation errors for missing
    SNI/pbk, bad pbk (32-byte base64url) or sid (hex).
  - XHTTP (incl. splithttp alias) + HTTPUpgrade transports with
    mode/extra/host/path; extra is a raw string parsed at
    config-gen, invalid JSON is a named error. Trojan/VMess
    xhttp/httpupgrade work through the same parser.
  - allowInsecure ON by default everywhere (program setting,
    manual form, QR/clipboard/subscription import), one-time
    migration for Mod1 installs, explicit allowInsecure=0 /
    insecure=0 in a link respected, TLS-only emission/export.
    Existing profiles are untouched until re-imported.
  - Old xtls security binds/maps to tls; quic transport imports
    as tcp (core dropped quic). Stock WireGuard is still a stub.
- **Mod3**: Reality core fix + Hysteria1/2 + WireGuard/
  AmneziaWG sidecars.
  - Reality EOF root cause: Mod1/Mod2 core Xray 25.3.6 predates
    REALITY X25519MLKEM768 (25.5.16); current servers reject its
    ClientHello. Core bumped to AndroidLibXrayLite v25.12.2
    (last 25.x: MLKEM Reality + allowInsecure still accepted;
    26.x makes allowInsecure fatal). API adapted to
    CoreController/startLoop/initCoreEnv; app always excluded
    from its own TUN. pbk normalized to raw base64url, SNI
    lowercased, spiderX percent-decoded, DNS queryStrategy
    UseIPv4, redacted reality log with core version + sid_len.
  - Sidecars built from source in CI (mod-plugins/ +
    .github/scripts/build-plugins.sh): libawg (WireGuard +
    AmneziaWG netstack, keepalive/MTU clamp/reserved/AWG
    params), libhysteria1 (mihomo transport/hysteria; upstream
    Hy1 core cannot build on Go 1.24), libhysteria2 (upstream
    apernet/hysteria app/v2.6.1 pinned commit, cloned in CI).
    Loopback SOCKS5, stderr drained to ring log, watchdog
    restart cap 5, connected ping through live sidecar,
    group real-delay best-of-3 for sidecar profiles.
  - EConfigType: HYSTERIA2=9, SSH=11, AMNEZIAWG=12, DNSTT=13,
    SLIPSTREAM=14, HYSTERIA1=15 (8/10 gaps kept, no renumber).
  - Import/export/manual forms: hysteria2:// hy2:// hysteria://
    wireguard:// wg:// awg:// vpn:// (base64url plain .conf,
    incl. S3/S4/I1-I5) and raw .conf; allowInsecure default ON
    for Hy1/Hy2 import, explicit 0 respected; base64 keys never
    form-decoded (+ preserved).
- **Mod4**: SSH + DNSTT + Slipstream sidecars
  (libssh/libdnstt/libslipstream built from mod-plugins/ in CI),
  ssh:// dnst:// dnstt:// slipstream:// + Slipstreamplus/DNST
  base64-JSON import, share/export, manual forms with inner
  backend picker (SOCKS/SSH/Shadowsocks) for DNSTT/Slipstream,
  connected ping + group best-of-3 through live sidecar.
  Limits: SSH/DNSTT/Slipstream are TCP-only; Slipstream cert
  pinning is stored, not enforced.
- **Mod5**: DNS Changer mode. Main menu → DNS Changer:
  primary/secondary DNS IP entered once (saved in app storage
  only, never in this repo), Cloudflare/Google/Quad9/AdGuard
  presets, Activate = DNS-only VPN (TUN advertises the chosen
  DNS and routes only those IPs /32 or /128; everything else
  bypasses the VPN; DNS packets via tun2socks + core freedom),
  Test button (real A query to the chosen server, answer + ms).
  Mutually exclusive with a connected config. Limits: Android
  Private DNS must be Off; apps with hardcoded DoH ignore
  system DNS. Mod4 behaviour otherwise frozen.
- **Mod6**: DNS control surfaces. Separate main-page
  DNS Changer toggle button (long-press opens edit/Test),
  separate DNS Changer quick-settings tile beside the config
  tile, and a switch-to-other-mode action in the foreground
  notification beside Stop. All surfaces go through one
  serialized mode switch: one VPN, last tap wins, rapid
  alternate taps settle on the final mode. Mod5 behaviour
  otherwise frozen.
- **Mod7**: user asked to remove the DNS
  notification-area switch after Mod6 would not install over
  Mod5 ("App not installed" = fresh debug-key signature
  mismatch; uninstall the old build first). Separate DNS QS
  tile and notification switch action removed, single tile +
  notification back to Mod5 behaviour; main-page DNS Changer
  toggle button kept. Everything else Mod6-frozen.
- **Mod8** (this): user confirmed Mod7 works as it should and
  asked for the DNS switch alongside the VPN switch in the
  notification area. Separate DNS Changer QS tile re-added
  (config tile now config-only again, both active tiles refreshed
  on every mode change, all surfaces through the serialized
  ModeSwitch); long-pressing the DNS tile opens the DNS Changer
  settings screen exactly (QS_TILE_PREFERENCES routing in
  MainActivity), long-pressing the V tile opens the main screen.
  Notification switch action NOT re-added. Everything else
  Mod7-frozen.
- **Mod9**: stability/crash pack (serialized control, disconnect
  wins, tun2socks output drain, watchdog + auto-reconnect, crash log).
- **Mod10**: group Real-delay best-of-3 next to each config.
- **Mod11**: in-app updater (this repo's `1.7.33-modN` releases) +
  Latest-release button + backup/restore.

Releases: tag `1.7.33-modN`, title "v2rayNG 1.7.33 ModN", assets
`v2rayNG_1.7.33-ModN_<abi>.apk`, published by CI from versionName.
Debug-signed until the owner adds `APP_KEYSTORE_*` secrets
(uninstall previous 1.7.33 Mod build before installing a newer one).
