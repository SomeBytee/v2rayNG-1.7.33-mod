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
- **Mod2** (this): ping fix + Reality/XHTTP/HTTPUpgrade + mux +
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
- **Mod3** (next, after Mod2 ping verdict): Hysteria1 + Hysteria2
  + WireGuard/AmneziaWG sidecars.
- **Mod4**: SSH + DNSTT + Slipstream sidecars; QR/clipboard/
  subscription import for every config type.
- **Mod5**: stability/crash pack (serialized control, disconnect
  wins, tun2socks output drain, watchdog + auto-reconnect, crash log).
- **Mod6**: group Real-delay best-of-3 next to each config.
- **Mod7**: in-app updater (this repo's `1.7.33-modN` releases) +
  Latest-release button + backup/restore.

Releases: tag `1.7.33-modN`, title "v2rayNG 1.7.33 ModN", assets
`v2rayNG_1.7.33-ModN_<abi>.apk`, published by CI from versionName.
Debug-signed until the owner adds `APP_KEYSTORE_*` secrets
(uninstall previous 1.7.33 Mod build before installing a newer one).
