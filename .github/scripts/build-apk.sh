#!/usr/bin/env bash
# Build the APK. Signing: if APP_KEYSTORE_BASE64 secret exists
# (passed via env by the workflow shell), build signed release;
# otherwise debug-signed fallback. Adding signing secrets later
# needs no workflow edit. Muse edits this script / config.env.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
# shellcheck disable=SC1091
source .github/ci/config.env
# Mirror output to a log; on failure emit the tail as ::error::
# annotations so the cause is visible via the public checks API
# (job logs themselves need admin rights to download).
BUILD_LOG="$(mktemp)"
exec > >(tee "$BUILD_LOG") 2>&1
trap 'rc=$?; if [ $rc -ne 0 ]; then sleep 1; tail -n 80 "$BUILD_LOG" | sed -e "s/%/%25/g" | awk "BEGIN{RS=\"\"} {gsub(/\n/,\"%0A\"); print \"::error::build-apk tail: \" \$0}"; fi' EXIT
echo "== build-apk: java=$(java -version 2>&1 | head -n1)"
echo "== build-apk: config JAVA=$JAVA_VERSION platform=$ANDROID_PLATFORM buildTools=$ANDROID_BUILD_TOOLS core=$CORE_AAR_TAG"

# SDK components from config (editable without workflow changes)
if command -v sdkmanager >/dev/null 2>&1; then
  yes | sdkmanager --licenses >/dev/null 2>&1 || true
  sdkmanager "platforms;android-$ANDROID_PLATFORM" "build-tools;$ANDROID_BUILD_TOOLS" >/dev/null
fi
echo "sdk.dir=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}" > V2rayNG/local.properties

# Gradle/AGP 7.2.1 wants JDK $GRADLE_JAVA_VERSION, while the
# setup steps ran on JDK $JAVA_VERSION (sdkmanager needs 17+).
# GitHub runners preinstall several Temurin JDKs; pick the
# matching one, else download it from Adoptium.
want="${GRADLE_JAVA_VERSION:-11}"
jdk=""
for d in /usr/lib/jvm/temurin-"$want"-jdk-* /usr/lib/jvm/*-"$want"-* /opt/hostedtoolcache/Java_Temurin-Hotspot_jdk/"$want".*/*/x64; do
  if [ -x "$d/bin/java" ]; then jdk="$d"; break; fi
done
if [ -z "$jdk" ]; then
  echo "== build-apk: JDK $want not preinstalled, downloading Temurin"
  tmpjdk="$(mktemp -d)"
  curl -fL --retry 3 -o "$tmpjdk/jdk.tar.gz" \
    "https://api.adoptium.net/v3/binary/latest/$want/ga/linux/x64/jdk/hotspot/normal/eclipse"
  tar -xzf "$tmpjdk/jdk.tar.gz" -C "$tmpjdk"
  jdk="$(find "$tmpjdk" -maxdepth 1 -type d -name 'jdk*' | head -n1)"
fi
test -n "$jdk" && test -x "$jdk/bin/java"
export JAVA_HOME="$jdk"
export PATH="$JAVA_HOME/bin:$PATH"
echo "== build-apk: gradle java=$("$JAVA_HOME/bin/java" -version 2>&1 | head -n1) ($JAVA_HOME)"

cd V2rayNG
chmod 755 gradlew
if [ -n "${APP_KEYSTORE_BASE64:-}" ]; then
  echo "== build-apk: keystore secret present, signed release build"
  echo "$APP_KEYSTORE_BASE64" | base64 -d > "$RUNNER_TEMP/android_keystore.jks"
  ./gradlew "$GRADLE_TASK_RELEASE" \
    -Pandroid.injected.signing.store.file="$RUNNER_TEMP/android_keystore.jks" \
    -Pandroid.injected.signing.store.password="${APP_KEYSTORE_PASSWORD:-}" \
    -Pandroid.injected.signing.key.alias="${APP_KEYSTORE_ALIAS:-}" \
    -Pandroid.injected.signing.key.password="${APP_KEY_PASSWORD:-}"
else
  echo "::warning::No APP_KEYSTORE_BASE64 secret; building debug-signed APK (fresh debug key per run, uninstall previous Mod build before installing)."
  ./gradlew "$GRADLE_TASK_DEBUG"
fi
find app/build/outputs/apk -name '*.apk' -exec ls -la {} \;
