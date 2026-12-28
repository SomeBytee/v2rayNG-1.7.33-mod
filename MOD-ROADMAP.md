# v2rayNG 1.7.33 Mod — roadmap

Personal modified v2rayNG based strictly on upstream **1.7.33**
(2dust/v2rayNG, commit `09d854dc`, GPL-3.0 — see LICENSE).
Package `com.v2ray.ang.mod1733`, label **v2rayNG 1.7.33 Mod**,
installs alongside the original app and the 1.9.39 Mod app.

The 1.7.33 UI, connect and ping behaviour is frozen as-is;
features are added in staged Mods, one aspect at a time.

- **Mod1** (this): renamed alongside package, CI (frozen workflow
  shells + editable `.github/ci/config.env` and `.github/scripts/`),
  Xray core swapped to AndroidLibXrayLite v25.3.6 (same generation
  as the 1.9.39 Mod line, accepts allowInsecure) with only the
  minimal API adaptations (`initV2Env`/`measureDelay`/
  `measureOutboundDelay` gained a second argument). No new
  protocols yet — Mod1 proves install + stock configs + ping feel.
- **Mod2**: Reality (+Vision, EOF-proofed: allowInsecure never
  emitted inside realitySettings, fingerprint defaults to chrome,
  no mux/fragment on Reality, import validation) + XHTTP /
  HTTPUpgrade transports; allowInsecure default ON for TLS only.
- **Mod3**: Hysteria2 + Hysteria1 + WireGuard/AmneziaWG sidecars.
- **Mod4**: SSH + DNSTT + Slipstream sidecars; QR/clipboard/
  subscription import for every config type.
- **Mod5**: stability/crash pack (serialized control, disconnect
  wins, tun2socks output drain, watchdog + auto-reconnect, crash log).
- **Mod6**: ping pack (warm tap-tap connected ping, plain
  "Testing...", no fade/counters; group Real-delay best-of-3).
- **Mod7**: in-app updater (this repo's `1.7.33-modN` releases) +
  Latest-release button + backup/restore.

Releases: tag `1.7.33-modN`, title "v2rayNG 1.7.33 ModN", assets
`v2rayNG_1.7.33-ModN_<abi>.apk`, published by CI from versionName.
Debug-signed until the owner adds `APP_KEYSTORE_*` secrets
(uninstall previous 1.7.33 Mod build before installing a newer one).
