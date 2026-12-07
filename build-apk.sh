#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ -z "${ANDROID_HOME:-}${ANDROID_SDK_ROOT:-}" ]]; then
  echo "[ERROR] Set ANDROID_HOME or ANDROID_SDK_ROOT" >&2; exit 1
fi
SWDS_KEYSTORE_PATH="$(realpath "${SWDS_KEYSTORE_PATH:-app/release.jks}")"
export SWDS_KEYSTORE_PATH
if [[ ! -f "$SWDS_KEYSTORE_PATH" || -z "${SIGNING_PASSWORD:-}" ]]; then
  echo "[ERROR] The original private app-signing keystore and SIGNING_PASSWORD are required." >&2
  echo "Do not use ci-fallback.jks for an update of an installed production app." >&2
  exit 1
fi
./gradlew --no-daemon :app:assembleRelease
echo "APK: app/build/outputs/apk/release/app-release.apk"
