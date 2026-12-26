#!/usr/bin/env bash
# Builds Cluster Map (MG4, SWI68) without Gradle: aapt2 -> javac -> D8 -> sign (v1+v2).
# Reuses your mg4-calm-launcher toolchain + platform key if this project sits next to it.
# Usage: ./build.sh
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SIB="$ROOT/../mg4-calm-launcher"
T="$ROOT/tools"
APP="$ROOT/app"
OUT="$ROOT/build"

# Prefer the launcher's tools/ (it already has aapt2, android.jar, d8.jar) if ours is bare.
if [ ! -x "$T/aapt2" ] && [ -x "$SIB/tools/aapt2" ]; then T="$SIB/tools"; fi
AAPT2="$T/aapt2"
ANDROID_JAR="$T/android.jar"
D8="$T/d8.jar"

KEYSTORE="${KEYSTORE:-$ROOT/keys/platform.p12}"
if [ ! -f "$KEYSTORE" ] && [ -f "$SIB/keys/platform.p12" ]; then KEYSTORE="$SIB/keys/platform.p12"; fi
KEY_PASS="${KEY_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-platform}"

source "$ROOT/version.properties"
OUT_NAME="ClusterMap-$VERSION_NAME.apk"

PLATFORM_URL="https://dl.google.com/android/repository/platform-28_r06.zip"
PLATFORM_SHA256="8452dbbf9668a428abb243c4f02a943b7aa83af3cca627629a15c4c09f28e7bd"
ANDROID_JAR_SHA256="d20853d289a5161d9cf1c1268d7923076487d4fa68c970b0733e2d5a0ccfc3c5"
R8_URL="https://dl.google.com/dl/android/maven2/com/android/tools/r8/8.5.35/r8-8.5.35.jar"
R8_SHA256="4733945987ee0a840fafc34080b135259e01678412e07212b23f706334290294"
APKSIG_URL="https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/8.5.2/apksig-8.5.2.jar"
APKSIG_SHA256="c4f6fdf2148490296f422a7eb37647ea11d1c3b02f1f2349c33ce257f3c29b1f"

hash_ok(){ [ "$(sha256sum "$1" | cut -d' ' -f1)" = "$2" ]; }
TMP_DL="$(mktemp -d)"; trap 'rm -rf "$TMP_DL"' EXIT

if [ ! -x "$AAPT2" ]; then
  echo "ERROR: aapt2 not found. Copy it from your mg4-calm-launcher/tools/ into $ROOT/tools/ (or keep this project next to mg4-calm-launcher)."; exit 1
fi

mkdir -p "$ROOT/tools"
if [ ! -f "$ANDROID_JAR" ]; then
  echo "==> android.jar missing: downloading Android API 28 platform"
  curl -fsSL --retry 3 -o "$TMP_DL/p.zip" "$PLATFORM_URL" && hash_ok "$TMP_DL/p.zip" "$PLATFORM_SHA256" \
    && unzip -q -o "$TMP_DL/p.zip" android-9/android.jar -d "$TMP_DL" && hash_ok "$TMP_DL/android-9/android.jar" "$ANDROID_JAR_SHA256" \
    && mv "$TMP_DL/android-9/android.jar" "$ROOT/tools/android.jar" || { echo "ERROR: could not fetch android.jar — attach tools/android.jar (API 28)."; exit 1; }
  ANDROID_JAR="$ROOT/tools/android.jar"
fi
if [ ! -f "$D8" ]; then
  echo "==> d8.jar missing: downloading R8/D8 8.5.35"
  curl -fsSL --retry 3 -o "$ROOT/tools/d8.jar" "$R8_URL" && hash_ok "$ROOT/tools/d8.jar" "$R8_SHA256" \
    || { echo "ERROR: could not fetch d8.jar — attach tools/d8.jar (R8 8.5.35)."; exit 1; }
  D8="$ROOT/tools/d8.jar"
fi
SIGN_CP="$D8"
if ! unzip -l "$D8" 'com/android/apksig/ApkSigner.class' >/dev/null 2>&1; then
  if [ ! -f "$ROOT/tools/apksig.jar" ]; then
    echo "==> apksig.jar missing: downloading apksig 8.5.2"
    curl -fsSL --retry 3 -o "$ROOT/tools/apksig.jar" "$APKSIG_URL" && hash_ok "$ROOT/tools/apksig.jar" "$APKSIG_SHA256" \
      || { echo "ERROR: could not fetch apksig.jar."; exit 1; }
  fi
  SIGN_CP="$D8:$ROOT/tools/apksig.jar"
fi

if [ ! -f "$KEYSTORE" ]; then
  echo "ERROR: signing key not found. Expected keys/platform.p12 here or in ../mg4-calm-launcher/keys/."; exit 1
fi

rm -rf "$OUT"; mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex" "$OUT/tools"

echo "==> resources (aapt2)"
"$AAPT2" compile --dir "$APP/res" -o "$OUT/res/compiled.zip"
"$AAPT2" link -I "$ANDROID_JAR" \
  --manifest "$APP/AndroidManifest.xml" \
  -A "$APP/assets" \
  --min-sdk-version 26 --target-sdk-version 28 \
  --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
  --java "$OUT/gen" -o "$OUT/base.apk" "$OUT/res/compiled.zip"

echo "==> java (javac, release 8)"
find "$APP/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -nowarn -encoding UTF-8 --release 8 -classpath "$ANDROID_JAR" -d "$OUT/classes" @"$OUT/sources.txt"

echo "==> dex (D8)"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
java -cp "$D8" com.android.tools.r8.D8 --release --min-api 26 --lib "$ANDROID_JAR" --output "$OUT/dex" @"$OUT/classes.txt"
test -f "$OUT/dex/classes.dex"

echo "==> package"
cp "$OUT/base.apk" "$OUT/unsigned.apk"
(cd "$OUT/dex" && zip -q -X "$OUT/unsigned.apk" classes*.dex)

echo "==> sign (platform key)"
javac -nowarn -d "$OUT/tools" -cp "$SIGN_CP" "$ROOT/tools/src/Sign.java"
java -cp "$OUT/tools:$SIGN_CP" Sign "$KEYSTORE" "$KEY_PASS" "$KEY_ALIAS" "$OUT/unsigned.apk" "$OUT/$OUT_NAME"
test -f "$OUT/$OUT_NAME"
ls -la "$OUT/$OUT_NAME"
echo "Done -> build/$OUT_NAME"
