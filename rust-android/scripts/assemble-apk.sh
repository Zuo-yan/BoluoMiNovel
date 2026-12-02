#!/bin/sh
# Package the already-built arm64 Rust library into a debug APK.
# Application code stays in the cdylib. This script only runs the Android
# packager and a debug signature so the result can be installed.
set -eu
ROOT="$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-$HOME/android-sdk}"
BUILD_TOOLS="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
LIB="$ROOT/target/aarch64-linux-android/debug/libboluomi_android.so"
if [ ! -f "$LIB" ]; then
  echo "missing $LIB; build it with: cargo build -p boluomi-android --lib --target aarch64-linux-android" >&2
  exit 1
fi
WORK="$(mktemp -d)"
mkdir -p "$WORK/lib/arm64-v8a" "$WORK/assets"
cp "$LIB" "$WORK/lib/arm64-v8a/libboluomi_android.so"
cp -a "$ROOT/assets/." "$WORK/assets/"
UNSIGNED="$WORK/unsigned.apk"
"$BUILD_TOOLS/aapt" package -f \
  -M "$ROOT/apk/AndroidManifest.xml" \
  -A "$WORK/assets" \
  -I "$PLATFORM" \
  -F "$UNSIGNED"
(cd "$WORK" && "$BUILD_TOOLS/aapt" add -f "$UNSIGNED" lib/arm64-v8a/libboluomi_android.so)
ALIGNED="$WORK/aligned.apk"
"$BUILD_TOOLS/zipalign" -f 4 "$UNSIGNED" "$ALIGNED"
KEY="$WORK/debug.keystore"
keytool -genkeypair -keystore "$KEY" -storepass android -keypass android \
  -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" \
  -keyalg RSA -keysize 2048 -validity 10000 >/dev/null
OUT="${1:-$ROOT/boluomi-debug.apk}"
"$BUILD_TOOLS/apksigner" sign --ks "$KEY" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" "$ALIGNED"
"$BUILD_TOOLS/apksigner" verify "$OUT"
echo "wrote $OUT"
