#!/usr/bin/env bash
# Compile engine/ + harness/ with kotlinc against the ORT classes.jar (no Gradle).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ORT_CP="$ROOT/third_party/ort/classes.jar"
KOTLIN_LIB="${KOTLIN_LIB:-/data/data/com.termux/files/usr/opt/kotlin/lib}"
OUT="$ROOT/build/jvm"

[ -f "$ORT_CP" ] || "$ROOT/scripts/fetch-ort.sh"
[ -f "$ROOT/models/det.onnx" ] || "$ROOT/scripts/fetch-models.sh"
mkdir -p "$OUT"

mapfile -t SRC < <(find "$ROOT/engine/src/main/kotlin" "$ROOT/harness/src/main/kotlin" -name '*.kt' | sort)
kotlinc -nowarn -jvm-target 17 -cp "$ORT_CP" -d "$OUT/ocria-harness.jar" "${SRC[@]}"
echo "[build-jvm] $OUT/ocria-harness.jar  (${#SRC[@]} sources)"
