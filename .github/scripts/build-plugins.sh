#!/usr/bin/env bash
# Native sidecar plugins for added protocols (SSH, AmneziaWG,
# DNSTT, Slipstream, Hysteria1/2) will live in mod-plugins/ and
# be built here, copying lib*.so into V2rayNG/app/libs/<abi>/.
# Mod1 has no plugins yet; this hook exists so adding them later
# needs no workflow-shell edit. Muse edits this script.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
# shellcheck disable=SC1091
source .github/ci/config.env
if [ -d mod-plugins ] && [ -f mod-plugins/build.sh ]; then
  echo "== build-plugins: running mod-plugins/build.sh"
  bash mod-plugins/build.sh
else
  echo "== build-plugins: no mod-plugins yet, skipping (expected for Mod1)"
fi
