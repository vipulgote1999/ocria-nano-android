#!/usr/bin/env bash
# Copy the OCRia-nano-1 model package into models/ (not committed: 31 MB of weights).
#
# Source order: $OCRIANANO_MODELS, the proot liteparse cache, then Hugging Face.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DST="$ROOT/models"
PROOT_CACHE="$PREFIX/var/lib/proot-distro/containers/debian/rootfs/root/.cache/liteparse/models/ocria-nano"
mkdir -p "$DST"

if [ -n "${OCRIANANO_MODELS:-}" ] && [ -d "$OCRIANANO_MODELS" ]; then
  cp -f "$OCRIANANO_MODELS"/* "$DST"/ 2>/dev/null || true
elif [ -f "$PROOT_CACHE/det.onnx" ]; then
  cp -f "$PROOT_CACHE"/*.onnx "$PROOT_CACHE"/*.json "$DST"/ 2>/dev/null || true
else
  BASE="https://huggingface.co/llamaindex/OCRia-nano-1/resolve/main"
  for f in det.onnx det.meta.json router.onnx rec_latin.onnx rec_latin.charset.json \
           rec_cjk.onnx rec_cjk.charset.json rec_rtl.onnx rec_rtl.charset.json \
           rec_world.onnx rec_world.charset.json tablenet.onnx; do
    echo "fetching $f"
    curl -fSL -o "$DST/$f" "$BASE/$f"
  done
fi

missing=0
for f in det.onnx router.onnx rec_latin.onnx rec_cjk.onnx rec_rtl.onnx rec_world.onnx tablenet.onnx; do
  [ -f "$DST/$f" ] || { echo "missing $f" >&2; missing=1; }
done
[ "$missing" = 0 ] && echo "[fetch-models] $(du -sh "$DST" | cut -f1) in $DST"
exit "$missing"
