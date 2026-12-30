#!/usr/bin/env bash
# Publish the ModN GitHub release, derived from versionName in
# V2rayNG/app/build.gradle: 1.7.33-mod1 -> tag 1.7.33-mod1,
# title "v2rayNG 1.7.33 Mod1", assets v2rayNG_1.7.33-Mod1_<abi>.apk.
# Idempotent: same versionName re-push refreshes assets (--clobber).
# Disable by setting PUBLISH_RELEASE=false in .github/ci/config.env.
# Muse edits this script / config.env; workflow shells never change.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
# shellcheck disable=SC1091
source .github/ci/config.env
if [ "${PUBLISH_RELEASE:-true}" != "true" ]; then
  echo "== publish-release: PUBLISH_RELEASE=false in config, skipping"
  exit 0
fi
VERSION=$(grep -oE 'versionName "[^"]+"' V2rayNG/app/build.gradle | head -n1 | sed -E 's/.*"([^"]+)".*/\1/')
BASE="${VERSION%-mod*}"
NUM="${VERSION##*-mod}"
if [ "$BASE" = "$VERSION" ] || ! printf '%s' "$NUM" | grep -qE '^[0-9]+$'; then
  echo "::error::versionName '$VERSION' does not match <base>-mod<N>"
  exit 1
fi
TAG="$VERSION"
TITLE="v2rayNG $BASE Mod$NUM"
echo "== publish-release: tag=$TAG title='$TITLE' core=$CORE_AAR_TAG"

mkdir -p release-apks
shopt -s nullglob globstar
count=0
for apk in V2rayNG/app/build/outputs/apk/**/release/*.apk \
           V2rayNG/app/build/outputs/apk/**/debug/*.apk; do
  name=$(basename "$apk")
  renamed="${name/_${VERSION}/_${BASE}-Mod${NUM}}"
  cp "$apk" "release-apks/$renamed"
  count=$((count + 1))
done
if [ "$count" -eq 0 ]; then
  echo "::error::No APKs found; nothing to publish"
  exit 1
fi
ls -la release-apks
sha256sum release-apks/*.apk

{
  echo "Modified v2rayNG based on upstream **$BASE**, build **Mod$NUM**."
  echo
  echo "- Package \`$APP_PACKAGE\` (**$APP_LABEL**) — installs alongside the original v2rayNG and the 1.9.39 Mod app; their profiles are untouched."
  echo "- Most phones need the **arm64-v8a** APK."
  echo "- Xray core: AndroidLibXrayLite $CORE_AAR_TAG."
  echo "- Commit: ${GITHUB_SHA:-local}"
  if [ -n "${APP_KEYSTORE_BASE64:-}" ]; then
    echo "- Signed with the repo owner's release key."
  else
    echo "- **Debug-signed build** (no release keystore configured): each CI build uses a fresh debug key, so **uninstall the previous 1.7.33 Mod build before installing this one**. Original v2rayNG is not affected."
  fi
  if [ "$NUM" = "8" ]; then
    echo
    echo "## New in Mod8: DNS Changer switch in the notification area"
    echo
    echo "- **Separate DNS Changer tile** in the quick-settings/notification panel, beside the existing V (config) tile. Each tile lights only for its own mode: DNS tile = DNS Changer, V tile = connected config. Tap either to switch (one VPN at a time, last tap wins)."
    echo "- **Long-press the DNS Changer tile** to land exactly on the DNS Changer settings screen in the app. Long-press the V tile for the main screen."
    echo "- Add the tile once: pull the panel down -> **Edit** -> drag **DNS Changer** in beside the V tile (Android does not auto-add a second tile)."
    echo "- **IMPORTANT — uninstall Mod7 first**, and stop its VPN: every CI build is debug-signed with a fresh key, so installing over the old build fails with Android's \"App not installed\". Install the **arm64-v8a** APK, not universal (universal over an arm64 install is a version downgrade and Android refuses it too). Profiles/settings are lost on uninstall, so re-import your subscription and re-enter your DNS IP once."
    echo "- Set Android **Private DNS to Off**, as in Mod5-Mod7."
    echo "- Everything else from Mod7 is unchanged: main-page DNS Changer ON/OFF button, DNS Changer mode, fast connect/ping, mux on by default, allowInsecure on by default, all protocols. The notification itself is unchanged (Stop only)."
  fi
  if [ "$NUM" = "5" ]; then
    echo
    echo "## New in Mod5: DNS Changer"
    echo
    echo "- Main menu (⋮) → **DNS Changer**: enter your DNS server IP once (e.g. your own Smart DNS), optional secondary, or pick a Cloudflare/Google/Quad9/AdGuard preset. Saved in the app only."
    echo "- **Activate**: only DNS queries go through the VPN to your DNS server; all other traffic stays direct, no config needed. **Deactivate** stops it."
    echo "- **Test DNS** button: queries a domain (default discord.com) against your DNS and shows the answer + ms, so you can verify Smart DNS rewrites."
    echo "- DNS Changer and a connected config cannot run together (Android allows one VPN): activating one stops the other."
    echo "- Set Android **Private DNS to Off** (Settings → Network → Private DNS), otherwise it bypasses the DNS Changer. Apps with built-in encrypted DNS (DoH) ignore system DNS."
    echo "- **Uninstall Mod4 first** (debug-signed, fresh key): profiles/settings are lost, so re-import your subscription and re-enter your DNS IP once."
    echo "- Everything from Mod4 is unchanged: fast connect/ping, mux on by default, allowInsecure on by default, all protocols."
  fi
  echo
  echo "See MOD-ROADMAP.md for what this mod adds. Based on 2dust/v2rayNG $BASE (GPL-3.0)."
} > release-notes.md

if gh release view "$TAG" >/dev/null 2>&1; then
  echo "Release $TAG exists; replacing assets"
  gh release upload "$TAG" release-apks/*.apk --clobber
  gh release edit "$TAG" --title "$TITLE" --notes-file release-notes.md
else
  gh release create "$TAG" release-apks/*.apk \
    --target "${GITHUB_SHA:-HEAD}" --title "$TITLE" --notes-file release-notes.md
fi
gh release view "$TAG" --json url --jq .url
