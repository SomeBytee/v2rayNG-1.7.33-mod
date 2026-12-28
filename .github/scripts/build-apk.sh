#!/usr/bin/env bash
# Build the APK. Signing: if APP_KEYSTORE_BASE64 secret exists
# (passed via env by the workflow shell), build signed release;
# otherwise debug-signed fallback. Adding signing secrets later
# needs no workflow edit. Muse edits this script / config.env.
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
# shellcheck disable=SC1091
source .github/ci/config.env
echo "== build-apk: java=$(java -version 2>&1 | head -n1)"
echo "== build-apk: config JAVA=$JAVA_VERSION platform=$ANDROID_PLATFORM buildTools=$ANDROID_BUILD_TOOLS core=$CORE_AAR_TAG"

# SDK components from config (editable without workflow changes)
if command -v sdkmanager >/dev/null 2>&1; then
  yes | sdkmanager --licenses >/dev/null 2>&1 || true
  sdkmanager "platforms;android-$ANDROID_PLATFORM" "build-tools;$ANDROID_BUILD_TOOLS" >/dev/null
fi
echo "sdk.dir=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}" > V2rayNG/local.properties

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
