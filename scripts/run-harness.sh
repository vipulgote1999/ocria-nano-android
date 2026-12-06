#!/usr/bin/env bash
# Run the headless parity harness on the Termux JVM with ORT's Android JNI libs.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KOTLIN_LIB="${KOTLIN_LIB:-/data/data/com.termux/files/usr/opt/kotlin/lib}"
JNI="$ROOT/third_party/ort/jni/arm64-v8a"

[ -f "$ROOT/build/jvm/ocria-harness.jar" ] || "$ROOT/scripts/build-jvm.sh"

export LD_LIBRARY_PATH="$JNI:${LD_LIBRARY_PATH:-}"
exec java -XX:+UseSerialGC -Xmx512m -Djava.library.path="$JNI" \
  -cp "$ROOT/build/jvm/ocria-harness.jar:$ROOT/third_party/ort/classes.jar:$KOTLIN_LIB/kotlin-stdlib.jar" \
  ocria.harness.MainKt "$@"
