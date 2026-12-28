#!/usr/bin/env bash
# Fetch binary assets CI needs but the repo does not carry:
#  1. libv2ray.aar (Xray core) — pinned tag + SHA-256 from config.env
#  2. Upstream 1.7.33 binary files (icons, libtun2socks.so,
#     gradle-wrapper.jar) from the pinned upstream commit tarball.
# Muse edits this script / config.env; workflow shells never change.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
# shellcheck disable=SC1091
source .github/ci/config.env

echo "== fetch-binaries: core $CORE_AAR_TAG from $CORE_AAR_URL"
mkdir -p V2rayNG/app/libs
curl -fL --retry 3 -o V2rayNG/app/libs/libv2ray.aar "$CORE_AAR_URL"
echo "libv2ray.aar sha256: $(sha256sum V2rayNG/app/libs/libv2ray.aar | cut -d' ' -f1)"
if [ -n "${CORE_AAR_SHA256:-}" ]; then
  echo "$CORE_AAR_SHA256  V2rayNG/app/libs/libv2ray.aar" | sha256sum -c -
fi

echo "== fetch-binaries: upstream $UPSTREAM_COMMIT binary assets"
tmp="$(mktemp -d)"
curl -fL --retry 3 -o "$tmp/upstream.tar.gz" "$UPSTREAM_TARBALL_URL"
tar -xzf "$tmp/upstream.tar.gz" -C "$tmp"
src="$(find "$tmp" -maxdepth 1 -type d -name 'v2rayNG-*' | head -n1)"
test -n "$src"
# Copy only binary files that are missing in this repo; never
# overwrite a tracked text file with the upstream version.
count=0
while IFS= read -r -d '' f; do
  rel="${f#"$src"/}"
  case "$rel" in
    V2rayNG/app/libs/libv2ray.aar) continue ;; # pinned core above wins
  esac
  if [ ! -e "$rel" ]; then
    mkdir -p "$(dirname "$rel")"
    cp "$f" "$rel"
    count=$((count + 1))
  fi
done < <(find "$src" -type f \( -name '*.png' -o -name '*.so' -o -name 'gradle-wrapper.jar' \) -print0)
echo "restored $count upstream binary files"
test -f V2rayNG/app/libs/arm64-v8a/libtun2socks.so
test -f V2rayNG/gradle/wrapper/gradle-wrapper.jar
ls -la V2rayNG/app/libs/
