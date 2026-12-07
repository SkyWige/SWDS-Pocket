#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

if [[ -z "${ANDROID_HOME:-}${ANDROID_SDK_ROOT:-}" ]]; then
  echo "[ERROR] Set ANDROID_HOME or ANDROID_SDK_ROOT" >&2
  exit 1
fi

KEYSTORE="${SWDS_KEYSTORE_PATH:-app/release.jks}"
if [[ -f "$KEYSTORE" && -n "${SIGNING_PASSWORD:-}" ]]; then
  export SWDS_KEYSTORE_PATH="$(realpath "$KEYSTORE")"
  echo "[INFO] Using configured private signing key."
else
  unset SWDS_KEYSTORE_PATH
  echo "[INFO] Using repository fallback key app/ci-fallback.jks."
fi

./gradlew --no-daemon :app:assembleRelease
echo "APK: app/build/outputs/apk/release/app-release.apk"
