#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
MODULE="$ROOT/module"
BUILD="$ROOT/build"
DIST="$ROOT/dist"

ANDROID_HOME="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "${ANDROID_HOME}" ]]; then
  echo "ERROR: set ANDROID_HOME (or ANDROID_SDK_ROOT)" >&2
  exit 1
fi

BUILD_TOOLS="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.0}"
ANDROID_JAR="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-35/android.jar}"
JAVAC="${JAVAC:-javac}"
KEYTOOL="${KEYTOOL:-keytool}"

for f in "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/d8" "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner" "$ANDROID_JAR"; do
  if [[ ! -e "$f" ]]; then
    echo "ERROR: missing $f" >&2
    exit 1
  fi
done

VERSION_NAME="$(grep -oE 'android:versionName="[^"]+"' "$MODULE/AndroidManifest.xml" | head -1 | sed 's/.*="//;s/"//')"
if [[ -z "$VERSION_NAME" ]]; then VERSION_NAME="dev"; fi

export JAVA_HOME="${JAVA_HOME:-}"
export PATH="$JAVA_HOME/bin:$PATH"

rm -rf "$BUILD" "$DIST"
mkdir -p "$BUILD/stubs" "$BUILD/classes" "$BUILD/dex" "$DIST"

echo "[1/6] compile Xposed stubs"
"$JAVAC" -source 8 -target 8 -cp "$ANDROID_JAR" -d "$BUILD/stubs" \
  $(find "$MODULE/stubs" -name '*.java')

echo "[2/6] compile module"
"$JAVAC" -source 8 -target 8 -cp "$ANDROID_JAR:$BUILD/stubs" -d "$BUILD/classes" \
  $(find "$MODULE/src" -name '*.java')

echo "[3/6] dex"
"$BUILD_TOOLS/d8" --release --min-api 24 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

echo "[4/6] resources"
"$BUILD_TOOLS/aapt2" compile --dir "$MODULE/res" -o "$BUILD/res.zip"
"$BUILD_TOOLS/aapt2" link -o "$BUILD/base.apk" \
  -I "$ANDROID_JAR" --manifest "$MODULE/AndroidManifest.xml" \
  -R "$BUILD/res.zip" --auto-add-overlay -A "$MODULE/assets" \
  --min-sdk-version 24 --target-sdk-version 31

cp "$BUILD/dex/classes.dex" "$BUILD/"
( cd "$BUILD" && zip -q -9 base.apk classes.dex )
rm -f "$BUILD/classes.dex"

# Optional: embed a user-supplied, patched libapp.so. Never commit this file.
if [[ -f "$MODULE/native/lib/arm64-v8a/libapp.so" ]]; then
  echo "      embedding optional libapp.so (do not redistribute)"
  ( cd "$MODULE/native" && zip -q -9 "$BUILD/base.apk" lib/arm64-v8a/libapp.so )
fi

echo "[5/6] align"
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

echo "[6/6] sign"
# Public release key for reproducible side-load updates. It is not a secret.
KEYSTORE="${KEYSTORE:-$ROOT/signing/aima-release.p12}"
STORE_PASS="${KEYSTORE_PASSWORD:-aima-release-pass}"
KEY_PASS="${KEYSTORE_KEY_PASSWORD:-$STORE_PASS}"
if [[ ! -f "$KEYSTORE" ]]; then
  mkdir -p "$(dirname "$KEYSTORE")"
  "$KEYTOOL" -genkeypair -storetype PKCS12 -keystore "$KEYSTORE" -alias aima \
    -storepass "$STORE_PASS" -keypass "$KEY_PASS" -keyalg RSA -keysize 2048 \
    -validity 10000 -dname "CN=AimaTweak, OU=AimaTweak, O=AimaTweak, C=CN" >/dev/null 2>&1
fi
"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$KEY_PASS" --out "$DIST/AimaTweak-LSP-$VERSION_NAME.apk" "$BUILD/aligned.apk"
"$BUILD_TOOLS/apksigner" verify "$DIST/AimaTweak-LSP-$VERSION_NAME.apk"
echo "Built: $DIST/AimaTweak-LSP-$VERSION_NAME.apk"
