#!/usr/bin/env bash
# Build the native sidecar plugins and copy them into
# V2rayNG/app/libs/<abi>/ as lib<name>.so (executables with a .so
# name, launched from nativeLibraryDir like libhysteria2.so).
#
#   libssh.so        mod-plugins/cmd/libssh        (SSH)
#   libawg.so        mod-plugins/cmd/libawg        (WireGuard/AmneziaWG)
#   libdnstt.so      mod-plugins/cmd/libdnstt      (DNSTT)
#   libslipstream.so mod-plugins/cmd/libslipstream (Slipstream)
#   libhysteria1.so  mod-plugins/cmd/libhysteria1  (Hysteria1)
#   libhysteria2.so  upstream apernet/hysteria ./app (Hysteria2)
#
# Hysteria2 is NOT vendored and no binary is committed: CI clones
# the pinned upstream tag below and verifies the exact commit.
# That commit is the hysteria submodule pin of the 1.9.39 Mod line
# (app/v2.6.1), so this build ships the same Hysteria2 the user
# already tested there. Bump tag+commit together, deliberately.
#
# Hook contract (frozen workflow shell): Go (config.env
# GO_VERSION) and NDK (NDK_VERSION, ANDROID_NDK_HOME set) are
# already installed; this script runs after fetch-binaries.sh.
# It only ever writes the six lib*.so names above under
# V2rayNG/app/libs/<abi>/ and never touches libv2ray.aar or the
# fetched libtun2socks.so (verified by checksum at the end).
#
# Local/debug knobs (never set in CI): BUILD_PLUGINS_ABIS="arm64-v8a"
# builds one ABI; HYSTERIA2_SRC=/path/to/clone reuses a checkout
# (commit still verified); SKIP_HYSTERIA2=1 skips the Hy2 build.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
ROOT="$(pwd)"
# shellcheck disable=SC1091
source .github/ci/config.env

# Mirror output to a log; on failure emit the tail as ::error::
# annotations so the cause is visible via the public checks API
# (same pattern as build-apk.sh).
BUILD_LOG="$(mktemp)"
exec > >(tee "$BUILD_LOG") 2>&1
trap 'rc=$?; if [ $rc -ne 0 ]; then sleep 1; tail -n 80 "$BUILD_LOG" | sed -e "s/%/%25/g" | awk "BEGIN{RS=\"\"} {gsub(/\n/,\"%0A\"); print \"::error::build-plugins tail: \" \$0}"; fi' EXIT

HYSTERIA2_TAG="app/v2.6.1"
HYSTERIA2_COMMIT="401ed5245d9bdfe0a35d629a8d977f256da07a75"
HYSTERIA2_REPO="https://github.com/apernet/hysteria.git"

# setup-ndk ships a stripped NDK (no clang/ld.lld binaries,
# only target wrappers) which cannot link Go cgo binaries.
# Prefer a complete toolchain: env NDK if complete, else any
# runner-preinstalled SDK NDK, else download the full NDK.
ndk_complete() {
  local tc="$1/toolchains/llvm/prebuilt/linux-x86_64/bin"
  [ -x "$tc/clang" ] && [ -x "$tc/ld.lld" ]
}
NDK=""
for cand in "${ANDROID_NDK_HOME:-}" "${NDK_HOME:-}" \
    /usr/local/lib/android/sdk/ndk/* \
    "${ANDROID_SDK_ROOT:-/nonexistent}"/ndk/* \
    "${ANDROID_HOME:-/nonexistent}"/ndk/*; do
  [ -n "$cand" ] && [ -d "$cand" ] || continue
  if ndk_complete "$cand"; then NDK="$cand"; break; fi
  echo "== build-plugins: incomplete NDK skipped: $cand"
done
if [ -z "$NDK" ]; then
  echo "== build-plugins: downloading full NDK r27d"
  tmp_ndk="$(mktemp -d)"
  curl -fL --retry 3 -o "$tmp_ndk/ndk.zip" \
    "https://dl.google.com/android/repository/android-ndk-r27d-linux.zip"
  (cd "$tmp_ndk" && unzip -q ndk.zip)
  NDK="$tmp_ndk/android-ndk-r27d"
fi
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
if ! ndk_complete "$NDK"; then
  echo "ERROR: no complete NDK toolchain at $TOOLCHAIN" >&2
  ls "$TOOLCHAIN" | head -30 >&2 || true
  exit 1
fi
command -v go >/dev/null 2>&1 || { echo "ERROR: go not on PATH" >&2; exit 1; }
# setup-ndk r27 shipped without the plain clang symlink the
# target wrappers exec; repair from versioned clang if present.
if [ ! -e "$TOOLCHAIN/clang" ]; then
  echo "== build-plugins: clang symlink missing, toolchain contains:"
  ls "$TOOLCHAIN" | head -30
  for c in "$TOOLCHAIN"/clang-[0-9]*; do
    [ -e "$c" ] && ln -sf "$(basename "$c")" "$TOOLCHAIN/clang" && break
  done
fi

echo "== build-plugins: go=$(go version) config GO_VERSION=${GO_VERSION:-?} NDK_VERSION=${NDK_VERSION:-?}"
echo "== build-plugins: NDK=$NDK"
"$TOOLCHAIN/clang" --version | head -n1 || true
echo "== build-plugins: hysteria2 pinned $HYSTERIA2_TAG @ $HYSTERIA2_COMMIT"
grep -E 'metacubex/mihomo|amneziawg-go|dns-go-core' mod-plugins/go.mod || true

# abi:goarch:clang-target (API 21, same as libhysteria2.sh)
TARGETS=(
  "arm64-v8a:arm64:aarch64-linux-android21"
  "armeabi-v7a:arm:armv7a-linux-androideabi21"
  "x86_64:amd64:x86_64-linux-android21"
  "x86:386:i686-linux-android21"
)
PLUGINS=(libawg libhysteria1) # Mod3; libssh/libdnstt/libslipstream join in Mod4

# Fail loudly up front if any clang target is missing.
for entry in "${TARGETS[@]}"; do
  IFS=: read -r abi goarch clang_target <<<"$entry"
  if [ -n "${BUILD_PLUGINS_ABIS:-}" ]; then
    case " $BUILD_PLUGINS_ABIS " in *" $abi "*) ;; *) continue ;; esac
  fi
  if [ ! -x "$TOOLCHAIN/${clang_target}-clang" ]; then
    echo "ERROR: missing NDK clang: $TOOLCHAIN/${clang_target}-clang" >&2
    exit 1
  fi
done

# Remember pre-existing fetched binaries; prove we did not clobber.
declare -A BEFORE_SHA=()
for f in V2rayNG/app/libs/libv2ray.aar V2rayNG/app/libs/*/libtun2socks.so; do
  [ -f "$f" ] && BEFORE_SHA["$f"]="$(sha256sum "$f" | cut -d' ' -f1)"
done
if [ -f V2rayNG/app/libs/libv2ray.aar ]; then
  echo "== build-plugins: libv2ray.aar present, sha256 ${BEFORE_SHA[V2rayNG/app/libs/libv2ray.aar]} (must stay unchanged)"
else
  echo "== build-plugins: WARNING libv2ray.aar not present yet (fetch-binaries.sh normally runs first)"
fi

build_one() {
  # build_one <abi> <goarch> <clang-target> <out-file> <pkg> [extra ldflags]
  local abi="$1" goarch="$2" clang_target="$3" out="$4" pkg="$5" extra_ldflags="${6:-}"
  local goarm=""
  [ "$goarch" = "arm" ] && goarm="7"
  echo "== build $out (GOARCH=$goarch CC=${clang_target}-clang)"
  CGO_ENABLED=1 \
  CC="$TOOLCHAIN/${clang_target}-clang" \
  CGO_LDFLAGS="-Wl,-z,max-page-size=16384" \
  GOOS=android GOARCH="$goarch" GOARM="$goarm" \
    go build -trimpath -buildvcs=false \
      -ldflags "-s -w -buildid= $extra_ldflags" \
      -o "$out" "$pkg"
  test -s "$out"
}

# --- mod-plugins sidecars -------------------------------------------
cd "$ROOT/mod-plugins"
go mod download
echo "== build-plugins: go vet ./... (host)"
go vet ./...

for entry in "${TARGETS[@]}"; do
  IFS=: read -r abi goarch clang_target <<<"$entry"
  if [ -n "${BUILD_PLUGINS_ABIS:-}" ]; then
    case " $BUILD_PLUGINS_ABIS " in *" $abi "*) ;; *) continue ;; esac
  fi
  out_dir="$ROOT/V2rayNG/app/libs/$abi"
  mkdir -p "$out_dir"
  for plugin in "${PLUGINS[@]}"; do
    build_one "$abi" "$goarch" "$clang_target" \
      "$out_dir/${plugin}.so" "./cmd/${plugin}"
  done
done

# --- Hysteria2 from pinned upstream source --------------------------
if [ "${SKIP_HYSTERIA2:-}" = "1" ]; then
  echo "== build-plugins: SKIP_HYSTERIA2=1, not building libhysteria2.so (local debug only)"
else
  HY2_SRC="${HYSTERIA2_SRC:-}"
  HY2_TMP=""
  if [ -z "$HY2_SRC" ]; then
    HY2_TMP="$(mktemp -d)"
    HY2_SRC="$HY2_TMP/hysteria"
    echo "== build-plugins: cloning hysteria $HYSTERIA2_TAG"
    git clone --depth 1 --branch "$HYSTERIA2_TAG" "$HYSTERIA2_REPO" "$HY2_SRC"
  fi
  hy2_head="$(git -C "$HY2_SRC" rev-parse HEAD)"
  echo "== build-plugins: hysteria checkout HEAD=$hy2_head"
  if [ "$hy2_head" != "$HYSTERIA2_COMMIT" ]; then
    echo "ERROR: hysteria commit mismatch: got $hy2_head want $HYSTERIA2_COMMIT ($HYSTERIA2_TAG)" >&2
    exit 1
  fi
  cd "$HY2_SRC"
  # ./app via the repo go.work (app+core+extras), exactly like the
  # 1.9.39 line's libhysteria2.sh. Stamp the version so
  # `libhysteria2.so version` does not say Unknown.
  HY2_LDFLAGS="-X github.com/apernet/hysteria/app/v2/cmd.appVersion=v2.6.1 -X github.com/apernet/hysteria/app/v2/cmd.appCommit=$HYSTERIA2_COMMIT"
  for entry in "${TARGETS[@]}"; do
    IFS=: read -r abi goarch clang_target <<<"$entry"
    if [ -n "${BUILD_PLUGINS_ABIS:-}" ]; then
      case " $BUILD_PLUGINS_ABIS " in *" $abi "*) ;; *) continue ;; esac
    fi
    out_dir="$ROOT/V2rayNG/app/libs/$abi"
    mkdir -p "$out_dir"
    build_one "$abi" "$goarch" "$clang_target" \
      "$out_dir/libhysteria2.so" "./app" "$HY2_LDFLAGS"
  done
  cd "$ROOT"
  [ -n "$HY2_TMP" ] && rm -rf "$HY2_TMP"
fi

# --- verify ----------------------------------------------------------
echo "== build-plugins: verifying outputs"
fail=0
for entry in "${TARGETS[@]}"; do
  IFS=: read -r abi goarch clang_target <<<"$entry"
  if [ -n "${BUILD_PLUGINS_ABIS:-}" ]; then
    case " $BUILD_PLUGINS_ABIS " in *" $abi "*) ;; *) continue ;; esac
  fi
  for plugin in "${PLUGINS[@]}" libhysteria2; do
    if [ "$plugin" = "libhysteria2" ] && [ "${SKIP_HYSTERIA2:-}" = "1" ]; then
      continue
    fi
    f="$ROOT/V2rayNG/app/libs/$abi/${plugin}.so"
    if [ ! -s "$f" ]; then
      echo "ERROR: missing or empty $f" >&2
      fail=1
    fi
  done
done
[ "$fail" -eq 0 ] || exit 1

for f in "${!BEFORE_SHA[@]}"; do
  now="$(sha256sum "$ROOT/$f" | cut -d' ' -f1)"
  if [ "$now" != "${BEFORE_SHA[$f]}" ]; then
    echo "ERROR: build-plugins clobbered pre-existing $f" >&2
    exit 1
  fi
done
echo "== build-plugins: pre-existing libv2ray.aar/libtun2socks.so unchanged"

echo "== build-plugins: sidecars built:"
find "$ROOT/V2rayNG/app/libs" -name 'lib*.so' -exec ls -lh {} \; | sort -k9
find "$ROOT/V2rayNG/app/libs" -name 'lib*.so' -exec sha256sum {} \; | sort -k2
echo "== build-plugins: OK"
