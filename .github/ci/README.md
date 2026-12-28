# CI design — frozen shells, editable everything else

GitHub only runs `.github/workflows/*.yml`, and Muse's GitHub app
cannot edit files under `.github/workflows/` (separate permission).
So the two workflow files are **thin frozen shells, pasted once by
the repo owner and never edited again**:

- `.github/workflows/build.yml` — on push to `main` (and manual
  dispatch): reads config, sets up Java/Android/Go/NDK at the
  configured versions, runs the scripts below, uploads artifacts,
  publishes the ModN release. **One build per Mod.**
- `.github/workflows/release.yml` — manual dispatch only: same
  scripts, rebuild + re-publish current versionName. A redo button,
  not part of the normal flow (avoids double CI runs).

Everything variable lives in files Muse **can** edit and audit:

- `.github/ci/config.env` — JDK/Go/NDK/SDK versions, pinned core
  `libv2ray.aar` tag/URL/SHA-256, upstream binary-asset source,
  gradle tasks, `PUBLISH_RELEASE` on/off switch, app identity.
- `.github/scripts/fetch-binaries.sh` — downloads the pinned core
  aar (checksum-verified) and restores upstream binary assets
  (icons, `libtun2socks.so`, `gradle-wrapper.jar`) that the text
  snapshot in this repo does not carry.
- `.github/scripts/build-plugins.sh` — native sidecars hook
  (`mod-plugins/`), no-op until Mod3.
- `.github/scripts/build-apk.sh` — SDK components from config,
  signed release if `APP_KEYSTORE_*` secrets exist, else
  debug-signed fallback. Adding signing secrets later needs no
  workflow edit.
- `.github/scripts/publish-release.sh` — derives tag/title/assets
  from `versionName` (`1.7.33-modN` → tag `1.7.33-modN`, title
  "v2rayNG 1.7.33 ModN", `v2rayNG_1.7.33-ModN_<abi>.apk`),
  idempotent asset refresh, release notes.

Rules that keep the shells valid forever: no `secrets` context in
step `if:` (env flag instead), `platform-tools` only for
setup-android, `permissions: contents: write` declared up front.
Scripts echo config, versions and checksums into the CI log so any
run can be audited after the fact.
