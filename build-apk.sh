#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
SDK_DIR="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BUILD_TOOLS="$SDK_DIR/build-tools/36.1.0"
PLATFORM_JAR="$SDK_DIR/platforms/android-36/android.jar"

if ! java -version >/dev/null 2>&1; then
  echo "❌ Java (JDK 17+) is not installed."
  exit 1
fi
if [ ! -f "$PLATFORM_JAR" ]; then
  echo "❌ Android platform jar not found at $PLATFORM_JAR"
  exit 1
fi

echo "🧹 Cleaning build directory..."
rm -rf "$SCRIPT_DIR/build"
mkdir -p "$SCRIPT_DIR/build/gen" "$SCRIPT_DIR/build/obj" "$SCRIPT_DIR/build/dex" "$SCRIPT_DIR/assets/www"

echo "🔧 Compiling resources with aapt2..."
"$BUILD_TOOLS/aapt2" compile --dir "$SCRIPT_DIR/res" -o "$SCRIPT_DIR/build/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -I "$PLATFORM_JAR" \
  --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
  --java "$SCRIPT_DIR/build/gen" \
  -A "$SCRIPT_DIR/assets" \
  -o "$SCRIPT_DIR/build/unaligned.apk" \
  "$SCRIPT_DIR/build/res.zip"

echo "☕ Compiling Java sources..."
javac --release 11 \
  -classpath "$PLATFORM_JAR" \
  -d "$SCRIPT_DIR/build/obj" \
  "$SCRIPT_DIR/build/gen/com/soundpulse/app/R.java" \
  "$SCRIPT_DIR/src/com/soundpulse/app/AudioEngineService.java" \
  "$SCRIPT_DIR/src/com/soundpulse/app/SoundPulseTileService.java" \
  "$SCRIPT_DIR/src/com/soundpulse/app/HeadphoneAutoReceiver.java" \
  "$SCRIPT_DIR/src/com/soundpulse/app/ApkFileProvider.java" \
  "$SCRIPT_DIR/src/com/soundpulse/app/MediaListenerService.java" \
  "$SCRIPT_DIR/src/com/soundpulse/app/MainActivity.java"

echo "⚙️ Converting bytecode to DEX with d8..."
find "$SCRIPT_DIR/build/obj" -name "*.class" -print0 | xargs -0 \
  "$BUILD_TOOLS/d8" \
  --min-api 28 \
  --lib "$PLATFORM_JAR" \
  --output "$SCRIPT_DIR/build/dex"

cp "$SCRIPT_DIR/build/dex/classes.dex" "$SCRIPT_DIR/build/classes.dex"
(cd "$SCRIPT_DIR/build" && zip -q unaligned.apk classes.dex)

echo "📐 Aligning APK..."
"$BUILD_TOOLS/zipalign" -f 4 "$SCRIPT_DIR/build/unaligned.apk" "$SCRIPT_DIR/build/aligned.apk"

KEYSTORE="$SCRIPT_DIR/soundpulse-signing.p12"
if [ ! -f "$KEYSTORE" ]; then
  # Never create a new key: APKs signed with a different key cannot update the installed app.
  echo "❌ Signing key missing: $KEYSTORE"
  echo "   Restore it from ~/Documents/Pulse Apps Signing Key Backup/ (or your off-Mac copy)."
  exit 1
fi
# Password comes from the macOS Keychain (or KS_PASS) and is passed via the environment,
# so it never appears in this script, the shell history or the process list.
if [ -z "${KS_PASS:-}" ]; then
  KS_PASS="$(security find-generic-password -s "SoundPulse signing key" -w 2>/dev/null || true)"
fi
if [ -z "$KS_PASS" ]; then
  echo "❌ Signing key password not found in the Keychain (item: SoundPulse signing key)."
  exit 1
fi
export KS_PASS

echo "✍️ Signing APK..."
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-pass env:KS_PASS \
  --key-pass env:KS_PASS \
  --out "$SCRIPT_DIR/SoundPulse.apk" \
  "$SCRIPT_DIR/build/aligned.apk"
unset KS_PASS

echo "🔍 Verifying APK..."
"$BUILD_TOOLS/apksigner" verify --verbose "$SCRIPT_DIR/SoundPulse.apk" | grep -E "Verifies|Verified using"
"$BUILD_TOOLS/zipalign" -c -v 4 "$SCRIPT_DIR/SoundPulse.apk" | tail -n 1

echo "✅ Built: $SCRIPT_DIR/SoundPulse.apk"
