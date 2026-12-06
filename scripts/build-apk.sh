#!/usr/bin/env bash
# Build the arm64-v8a debug APK without Gradle:
#   aapt2 link  ->  kotlinc  ->  d8  ->  zip  ->  zipalign  ->  apksigner
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/build/apk"
ANDROID_JAR="${ANDROID_JAR:-$ROOT/third_party/android/android.jar}"
ORT="$ROOT/third_party/ort"
KOTLIN_LIB="${KOTLIN_LIB:-/data/data/com.termux/files/usr/opt/kotlin/lib}"
PKG="ocria.app"
VER="${VER:-0.1.0}"

[ -f "$ANDROID_JAR" ] || { echo "missing $ANDROID_JAR (download Sable android-platforms android-33)"; exit 1; }
[ -f "$ORT/classes.jar" ] || "$ROOT/scripts/fetch-ort.sh"

# --- assets: models + sample pages (never committed) -------------------------
mkdir -p "$ROOT/app/src/main/assets/models" "$ROOT/app/src/main/assets/samples"
"$ROOT/scripts/fetch-models.sh" >/dev/null
cp -f "$ROOT"/models/*.onnx "$ROOT"/models/*.json "$ROOT/app/src/main/assets/models/"
cp -f "$ROOT"/fixtures/receipt-scan.png "$ROOT"/fixtures/scanned-table.jpg "$ROOT"/fixtures/sample.pdf \
      "$ROOT/app/src/main/assets/samples/"

rm -rf "$OUT"
mkdir -p "$OUT/dex" "$OUT/stage/lib/arm64-v8a"

# --- 1. compile Kotlin ------------------------------------------------------
echo "[apk] kotlinc"
kotlinc -nowarn -jvm-target 1.8 \
  -cp "$ANDROID_JAR:$ORT/classes.jar" \
  -d "$OUT/classes.jar" \
  $(find "$ROOT/engine/src/main/kotlin" "$ROOT/app/src/main/kotlin" -name '*.kt' | sort)

# --- 2. resources + manifest + assets --------------------------------------
echo "[apk] aapt2 link"
aapt2 link \
  --manifest "$ROOT/app/src/main/AndroidManifest.xml" \
  -I "$ANDROID_JAR" \
  -A "$ROOT/app/src/main/assets" \
  --min-sdk-version 24 --target-sdk-version 33 \
  --version-code 1 --version-name "$VER" \
  -o "$OUT/base.apk"

# --- 3. dex ----------------------------------------------------------------
echo "[apk] d8"
d8 --lib "$ANDROID_JAR" --min-api 24 --output "$OUT/dex" \
  "$OUT/classes.jar" "$ORT/classes.jar" "$KOTLIN_LIB/kotlin-stdlib.jar"

# --- 4. package dex + native libs ------------------------------------------
echo "[apk] package"
cp "$OUT/dex/classes.dex" "$OUT/stage/classes.dex"
cp "$ORT"/jni/arm64-v8a/*.so "$OUT/stage/lib/arm64-v8a/"
(cd "$OUT/stage" && zip -q -r "$OUT/unsigned.apk" classes.dex lib)
(cd "$OUT" && zip -q "$OUT/unsigned.apk" -j base.apk >/dev/null 2>&1 || true)
# merge: base.apk (manifest+resources+assets) + dex + libs
rm -f "$OUT/merged.apk"
cp "$OUT/base.apk" "$OUT/merged.apk"
(cd "$OUT/stage" && zip -q -r "$OUT/merged.apk" classes.dex lib)

# --- 5. align + sign -------------------------------------------------------
echo "[apk] zipalign + apksigner"
zipalign -f -p 4 "$OUT/merged.apk" "$OUT/aligned.apk"

KS="$ROOT/build/debug.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
apksigner sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --min-sdk-version 24 --out "$ROOT/build/ocria-nano.apk" "$OUT/aligned.apk"

ls -la "$ROOT/build/ocria-nano.apk"
echo "[apk] built $ROOT/build/ocria-nano.apk"
