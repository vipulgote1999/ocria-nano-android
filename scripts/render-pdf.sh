#!/usr/bin/env bash
# Render a PDF fixture page to PNG at 250 DPI for the headless JVM harness.
# The APK renders PDFs with Android's PdfRenderer (see app/); this is fixture prep only.
# Uses pypdfium2 inside the proot Debian container (glibc aarch64 wheel).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PDF="${1:-fixtures/sample.pdf}"
OUT="${2:-fixtures/sample-page1.png}"
PAGE="${3:-1}"
proot-distro login debian -- bash -lc "cd '$ROOT' && python3 - <<'PY'
import pypdfium2 as pdfium
doc = pdfium.PdfDocument('$PDF')
page = doc[$PAGE - 1]
img = page.render(scale=250/72).to_pil()
img.save('$OUT', dpi=(250, 250))
print('rendered', '$OUT', img.size)
PY"
