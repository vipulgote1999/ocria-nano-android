#!/usr/bin/env bash
# Fetch com.microsoft.onnxruntime:onnxruntime-android and unpack it into third_party/ort.
# Usage: scripts/fetch-ort.sh [version]   (default 1.31.1 - same ORT as native LiteParse)
set -euo pipefail
VER="${1:-1.31.1}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="$ROOT/third_party/ort"
URL="https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/${VER}/onnxruntime-android-${VER}.aar"

mkdir -p "$OUT"
if [ -f "$OUT/classes.jar" ] && [ -f "$OUT/jni/arm64-v8a/libonnxruntime.so" ]; then
  echo "ORT ${VER} already unpacked in $OUT"
  exit 0
fi

echo "downloading $URL"
curl -fSL --retry 3 -o "$OUT/onnxruntime-android-${VER}.aar" "$URL"
rm -rf "$OUT/jni" "$OUT/classes.jar"
unzip -q -o "$OUT/onnxruntime-android-${VER}.aar" -d "$OUT"
echo "--- unpacked ---"
ls -la "$OUT" | head -20
echo "--- arm64 jni ---"
ls -la "$OUT/jni/arm64-v8a" 2>/dev/null || true
echo "ORT ${VER} ready in $OUT"
