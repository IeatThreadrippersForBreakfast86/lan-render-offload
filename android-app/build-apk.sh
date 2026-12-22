#!/usr/bin/env bash
# Build the LAN Render Kit APK without Gradle.
# Needs: Android SDK (platforms;android-34, build-tools;34.0.0), JDK 21, zip.
# Set ANDROID_SDK_ROOT if the SDK is not in /tmp/android-sdk.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/.." && pwd)"
SDK="${ANDROID_SDK_ROOT:-/tmp/android-sdk}"
if [ -z "${JAVA_HOME:-}" ]; then
  if [ -d "$ROOT/.toolchain/jdk-21.0.13.1+2" ]; then
    JAVA_HOME="$ROOT/.toolchain/jdk-21.0.13.1+2"
  fi
fi
if [ -n "${JAVA_HOME:-}" ]; then
  export JAVA_HOME
  export PATH="$JAVA_HOME/bin:$PATH"
fi

BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
[ -x "$BT/aapt2" ] || { echo "Android build-tools 34.0.0 not found at $BT (set ANDROID_SDK_ROOT)" >&2; exit 1; }
[ -f "$PLATFORM" ] || { echo "Android platform 34 not found at $PLATFORM" >&2; exit 1; }
command -v javac >/dev/null || { echo "javac not found (set JAVA_HOME)" >&2; exit 1; }
command -v zip >/dev/null || { echo "zip not found" >&2; exit 1; }

RELEASE="$ROOT/release"
for f in prism-offline.exe lanrender-0.2.0.jar lanrender-receiver.exe; do
  [ -s "$RELEASE/$f" ] || { echo "Missing $RELEASE/$f (build the release binaries first)" >&2; exit 1; }
done

BUILD="$HERE/build"
rm -rf "$BUILD"
mkdir -p "$BUILD/assets" "$BUILD/classes" "$BUILD/dex" "$BUILD/gen"

# Files packed into the kit ZIP by the app.
cp "$HERE/kit/START-HERE.bat" "$HERE/kit/README.txt" "$HERE/kit/run-receiver.bat" "$HERE/kit/mmc-pack.json" "$BUILD/assets/"
cp "$HERE/../prism-offline/install-local.sh" "$BUILD/assets/install-local.sh"
cp "$RELEASE/prism-offline.exe" "$RELEASE/lanrender-0.2.0.jar" "$RELEASE/lanrender-receiver.exe" "$BUILD/assets/"

echo "Compiling resources..."
"$BT/aapt2" compile --dir "$HERE/res" -o "$BUILD/res.zip"
"$BT/aapt2" link -o "$BUILD/unsigned.apk" -I "$PLATFORM" \
  --manifest "$HERE/AndroidManifest.xml" -A "$BUILD/assets" \
  --java "$BUILD/gen" --min-sdk-version 26 --target-sdk-version 34 \
  --version-code 5 --version-name 1.4.0 "$BUILD/res.zip"

echo "Compiling Java..."
find "$HERE/src" "$BUILD/gen" -name '*.java' > "$BUILD/sources.txt"
# -parameters avoids a D8 8.2.2 crash on bridge methods with null parameter names.
javac --release 8 -parameters -Xlint:-options -cp "$PLATFORM" -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "Making classes.dex..."
# shellcheck disable=SC2046
"$BT/d8" --release --min-api 26 --lib "$PLATFORM" --output "$BUILD/dex" $(find "$BUILD/classes" -name '*.class')

cp "$BUILD/unsigned.apk" "$BUILD/withdex.apk"
(cd "$BUILD/dex" && zip -q "$BUILD/withdex.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$BUILD/withdex.apk" "$BUILD/aligned.apk"

KS="$HERE/debug.keystore"
if [ ! -f "$KS" ]; then
  echo "Creating debug keystore..."
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
mkdir -p "$RELEASE"
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --ks-key-alias androiddebugkey --out "$RELEASE/lanrender-kit.apk" "$BUILD/aligned.apk"
"$BT/apksigner" verify --verbose "$RELEASE/lanrender-kit.apk" | head -n 4
ls -l "$RELEASE/lanrender-kit.apk"
echo "APK ready: $RELEASE/lanrender-kit.apk"
