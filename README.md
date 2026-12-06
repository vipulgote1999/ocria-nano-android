# ocria-android

Native, fully on-device Android port of the [OCRia-nano-1](https://huggingface.co/llamaindex/OCRia-nano-1)
document-parsing pipeline (line detector → script router → four CTC recognizers → LayoutNet)
built in Kotlin on `onnxruntime-android`.

Why: the reference implementation ([LiteParse](https://github.com/run-llama/liteparse)) is Rust with
no Android target. This project re-implements the same ONNX pipeline in Kotlin so it can ship inside
an APK with no proot, no Termux and no network at runtime.

## Status

Milestone 1: repository skeleton and ONNX Runtime acquisition.

## Layout

| Path | Purpose |
|---|---|
| `engine/` | Kotlin port of the pipeline (detector, router, recognizers, CTC decode, LayoutNet) |
| `harness/` | Headless parity + benchmark runner (no UI) |
| `app/` | Android UI (image/PDF pick, bbox overlay, Markdown/JSON tabs, timings) |
| `fixtures/` | Test pages and the golden reference output from native LiteParse |
| `scripts/` | `fetch-ort.sh`, `fetch-models.sh`, `build-apk.sh` |

## Setup

```bash
scripts/fetch-ort.sh 1.31.1
```

## Licences

- Ported pipeline logic is translated from LiteParse (Apache-2.0), © LlamaIndex.
- OCRia-nano-1 weights are released under the OCRia-nano-1 Model License (OpenRAIL-M based);
  personal / research use only. They are *not* committed to this repository.
