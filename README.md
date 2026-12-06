# ocria-android

Native, fully on-device Android port of the [OCRia-nano-1](https://huggingface.co/llamaindex/OCRia-nano-1)
document parsing pipeline in Kotlin on `onnxruntime-android`:

**line detector → script router → four CTC recognisers → LayoutNet (tables + 13 layout classes)**

The reference implementation ([LiteParse](https://github.com/run-llama/liteparse), Rust) has no
Android target and its published wheels are glibc-only (`manylinux`), so it cannot ship in an APK.
This project re-implements the same ONNX pipeline in Kotlin with no native code of its own, so the
APK needs no Termux, no proot and no network at runtime.

## Repository layout

| Path | Purpose |
|---|---|
| `engine/src/main/kotlin/ocria/` | The port: `Detector`, `Router`, `Recognizer`, `TableDecode`, `LayoutNet`, filters, projection |
| `harness/src/main/kotlin/ocria/harness/` | Headless runner: fixture in, result JSON out (no UI) |
| `app/src/main/kotlin/ocria/app/` | Android UI: the bench — page card with box overlay, staged progress, Markdown/Text/JSON result, instrument strip, run report |
| `DESIGN.md` | Design contract for the UI: audience, states, tokens, what was deliberately not done |
| `fixtures/` | Three parity pages and the golden reference JSON from native LiteParse |
| `reports/` | Generated parity + benchmark report (`scripts/report.py`) |
| `scripts/` | `fetch-ort.sh`, `fetch-models.sh`, `build-jvm.sh`, `build-apk.sh`, `gen-golden.sh`, `compare_*.py`, `bench.py`, `report.py` |

## Architecture

```
 page (image, or PDF via Android PdfRenderer at 250 dpi)
   │
   ├─ render at 250 dpi                          engine/OcriaEngine.render
   ├─ det.onnx            line detector          engine/Detector       (long side 1600, adaptive 2nd pass)
   │    └─ components → min-area rect → collinear merge → reading sort  (ported verbatim)
   ├─ perspective line crops                     engine/PageOps
   ├─ router.onnx         script per line        engine/Router         (latin | cjk | rtl | world, + flip)
   ├─ rec_{latin,cjk,rtl,world}.onnx  CTC        engine/Recognizer     (32 px tall, width-bucketed batches)
   │    └─ KEEP_CONF 0.75 cross-script correction, junk filters
   ├─ reading order + paragraphs                 engine/Projection     (row clustering; see limitations)
   ├─ tablenet.onnx       LayoutNet              engine/LayoutNet + TableDecode
   │    └─ 68-dim unit features, 1024 px ink canvas, 5 pair heads → cells/rows/cols + 13 classes
   └─ Markdown / Text / JSON                      engine/Doc
```

ONNX Runtime is the AAR from Maven (`com.microsoft.onnxruntime:onnxruntime-android:1.31.1`,
`libonnxruntime.so` + JNI shim), loaded dynamically — which is what lets the identical engine run
inside the APK and under the Termux JVM for the headless harness.

`intra_op_num_threads` is clamped to **1–4** in `OrtRuntime`: ORT schedules work onto the phone's
little A55 cores and spin-waits there, and 8 threads measured 4.5x slower than 2 on a warm device
(0.28 s / 1.63 s / 7.35 s for a 1536 px detector input at 1 / 2 / 4–8 threads).

## Setup

```bash
scripts/fetch-ort.sh        # ONNX Runtime AAR 1.31.1 (Maven) -> third_party/ort
scripts/fetch-models.sh     # OCRia-nano-1 weights -> models/ (31 MB, not committed)
```

Model sources: the proot Debian LiteParse cache, `$OCRIANANO_MODELS`, or Hugging Face.

## Headless harness

```bash
scripts/build-jvm.sh
scripts/run-harness.sh --image fixtures/scanned-table.jpg --dpi 150 --threads 2
scripts/run-harness.sh --describe            # model signatures, thread count, calibration
scripts/run-harness.sh --image fixtures/receipt-scan.png --dpi 72 --det   # detector boxes only
```

Output JSON carries `page`, `flip`, `lines[]` (text, bbox in page points, confidence, router
script), `tables[]` (rows of cell text), `blocks[]` (LayoutNet classes), `markdown` and per-stage
`timings`.

## Parity

```bash
scripts/gen-golden.sh                # once: golden JSON from native LiteParse in proot Debian
python3 scripts/compare_text.py      # text CER + line-box IoU, 3 fixtures
python3 scripts/compare_tables.py    # cell-text F1 (LayoutNet)
python3 scripts/bench.py             # per-stage timings, pages/s, thread sweep
python3 scripts/report.py            # regenerates reports/parity.md
```

Current results are in [`reports/parity.md`](reports/parity.md). Summary on this device:

| Fixture | Text CER (≤5%) | Line IoU (≥0.80) |
|---|---:|---:|
| `receipt-scan.png` | 0.035 | 0.864 |
| `scanned-table.jpg` | 0.025 | 0.929 |
| born-digital `sample.pdf` page | 0.001 | 0.865 |

Table cell-text F1 on the scanned Apple cash-flow table: **0.992** (125 golden cells, 127
predicted, 91% exact matches).

## APK

```bash
scripts/build-apk.sh     # aapt2 link → kotlinc → d8 → zip → zipalign → apksigner
```

Output `build/ocria-nano.apk` (~44 MB, arm64-v8a only, models and ORT `.so` bundled, no INTERNET
permission). The build needs a platform `android.jar` with real classes — the Termux `aapt` package
ships a resource-only jar, so point `ANDROID_JAR` at a full one:

```bash
ANDROID_JAR=third_party/android/android.jar scripts/build-apk.sh
```

Install (the Termux shell lacks install permissions; copy it out and tap it, or use adb):

```bash
cp build/ocria-nano.apk /sdcard/Download/
am start -a android.intent.action.VIEW -d "file:///sdcard/Download/ocria-nano.apk" \
         -t "application/vnd.android.package-archive"
```

Input handling: PDFs open through Android's own `PdfRenderer` with **every page** rendered on
demand (prev/next row for multi-page documents, parsed pages cached); images are decoded with
`inSampleSize` so a 12 MP photo stays under 20 MP, EXIF orientation is applied, and the page DPI
comes from the file metadata. The type is decided by magic bytes, not the name, so a PDF returned
as `report` still opens; TIFF, Office and SVG files get an actionable message. The OCR render is
capped at 3200 px on the long side (the detector sees 1600), which keeps a large phone photo from
allocating a 780 MB bitmap.

The app logs one line per parse (`logcat -s OCRiaNano`) **and** writes a run report through
MediaStore to `Download/OCRia/run-<timestamp>.json`: device, thread count, page, per-stage timings
and line/table/block counts. That report is the on-device evidence when the Termux shell cannot read
another app's logcat (`READ_LOGS` is not granted) — see `DESIGN.md` and the limitations below.

Automation hook: `am start -n ocria.app/.MainActivity --es sample receipt|table|pdf` runs a sample
on launch, and `--ez boxes false` starts with the box layer off.

### UI

Light and dark palettes, one accent hue, a 4-10-16 radius scale, 40 dp minimum touch targets,
cross-faded states (idle / working with the engine's stage label / result / empty result / error),
selectable result text, and a copy action per tab. The page is drawn with semantic boxes: accent for
a confident reading, caution under 0.75 confidence; double-tap toggles the layer.

## What is *not* ported

Documented approximations, all of which leave the parity numbers above inside their bars:

- **Grid projection** (`projection.rs`, 7.3k lines) is replaced by baseline-row clustering plus
  paragraph folding. Column and gutter detection, and grid/table reading order from the text layer,
  are absent.
- **Ruling lines** are not detected, so LayoutNet's `pairf` stays zero and the rule features are 0
  (a mode the model supports). Wrapped-row folding, the rule lattice and column squeezing in
  `decode.rs` are skipped, which is why a 37-row golden table comes back as 49 rows.
- **Projection signals** for the feature vector are absent (`proj = None`), the same path
  LiteParse takes for OCR-only pages.
- **RTL reordering** reverses a single visual run instead of running the unicode-bidi algorithm;
  homoglyph cleaning is limited to ASCII/Latin.
- Not implemented at all: Tesseract fallback, worker pools, DOCX/XLSX/PPTX conversion,
  header/footer stripping, table figures/images.
- The UI was written and compiled on the device but **not rendered for review**: the Termux shell
  cannot capture another app's screen (`screencap` is denied), so layout and typography have not
  been visually verified by the author. Treat the visual result as a first pass to critique.

## Licences

- This repository is Apache-2.0 (see `LICENSE` and `NOTICE`).
- The ported pipeline logic is a translation of LiteParse, © LlamaIndex, Apache-2.0.
- OCRia-nano-1 weights are under the OCRia-nano-1 Model License (OpenRAIL-M based): personal and
  research use; commercial use needs a licence from LlamaIndex above their revenue thresholds and
  for competing document-parsing products. The weights are **not** committed here.
- ONNX Runtime is MIT (Microsoft).
