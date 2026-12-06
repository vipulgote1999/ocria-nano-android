#!/usr/bin/env python3
"""Dump reference JSON for the parity fixtures from native LiteParse (proot Debian).

Run through scripts/gen-golden.sh, which executes it inside the glibc container.
Writes fixtures/golden/<fixture>.json with page geometry, text items (text, bbox,
confidence) and layout blocks/tables, in page coordinates.
"""
import dataclasses, json, os, sys, time

from liteparse import LiteParse

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
FIX = os.path.join(ROOT, "fixtures")
OUT = os.path.join(FIX, "golden")
DPI = 250.0
FILES = ["receipt-scan.png", "scanned-table.jpg", "sample.pdf"]


def bbox(o):
    return None if o is None else {"x": o.x, "y": o.y, "w": o.width, "h": o.height}


def main():
    os.makedirs(OUT, exist_ok=True)
    for name in FILES:
        path = os.path.join(FIX, name)
        if not os.path.exists(path):
            print(f"missing fixture {path}", file=sys.stderr)
            continue
        t0 = time.perf_counter()
        res = LiteParse(
            ocr_backend="ocria-nano",
            output_format="markdown",
            extract_blocks=True,
            extract_screenshots=True,
            dpi=DPI,
            max_pages=1,
            quiet=True,
        ).parse(path)
        elapsed = time.perf_counter() - t0

        pages = []
        for page, shot in zip(res.pages, res.screenshots):
            items = [
                {
                    "text": i.text,
                    "bbox": {"x": i.x, "y": i.y, "w": i.width, "h": i.height},
                    "confidence": i.confidence,
                }
                for i in (page.text_items or [])
                if i.text and i.text.strip()
            ]
            blocks = []
            for b in (page.blocks or []):
                e = {"kind": b.kind, "bbox": bbox(b.bbox), "level": b.level}
                if b.text:
                    e["text"] = b.text
                if b.rows:
                    e["rows"] = [[c.text or "" for c in row] for row in b.rows]
                blocks.append(e)
            pages.append({
                "page_num": page.page_num,
                "width": page.width,
                "height": page.height,
                "render": {"width": shot.width, "height": shot.height, "dpi": DPI},
                "text_items": items,
                "blocks": blocks,
            })

        doc = {
            "fixture": name,
            "engine": "liteparse(proot,ocria-nano)",
            "dpi": DPI,
            "elapsed_s": round(elapsed, 3),
            "num_pages": res.num_pages,
            "markdown": res.text or "",
            "pages": pages,
        }
        dst = os.path.join(OUT, name.rsplit(".", 1)[0] + ".json")
        with open(dst, "w", encoding="utf-8") as fh:
            json.dump(doc, fh, ensure_ascii=False, indent=1)
        print(f"{name}: {len(pages[0]['text_items'])} items, "
              f"{len(pages[0]['blocks'])} blocks, page {pages[0]['width']:.0f}x{pages[0]['height']:.0f}, "
              f"render {pages[0]['render']['width']}x{pages[0]['render']['height']}, "
              f"{elapsed:.2f}s -> {os.path.relpath(dst, ROOT)}")


if __name__ == "__main__":
    main()
