#!/usr/bin/env python3
"""Parity harness: per-page text CER and mean line-box IoU against the golden fixtures."""
import json, subprocess, sys, os, unicodedata

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIXTURES = [
    ("receipt-scan.png", "receipt-scan", None),
    ("scanned-table.jpg", "scanned-table", None),
    ("sample-page1.png", "sample", 250.0)  # already rendered at 250 dpi,
]

def norm(s):
    s = unicodedata.normalize("NFKC", s or "")
    return " ".join(s.split())

def lev(a, b):
    if a == b: return 0
    if not a: return len(b)
    if not b: return len(a)
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1):
            cur.append(min(prev[j] + 1, cur[j-1] + 1, prev[j-1] + (ca != cb)))
        prev = cur
    return prev[-1]

def cer(ref, hyp):
    ref, hyp = norm(ref), norm(hyp)
    return lev(ref, hyp) / max(1, len(ref))

def iou(a, b):
    ax0, ay0 = a["x"], a["y"]; ax1, ay1 = ax0 + a["w"], ay0 + a["h"]
    bx0, by0, bw, bh = b; bx1, by1 = bx0 + bw, by0 + bh
    ix, iy = max(ax0, bx0), max(ay0, by0)
    ax, ay = min(ax1, bx1), min(ay1, by1)
    if ax <= ix or ay <= iy: return 0.0
    inter = (ax - ix) * (ay - iy)
    return inter / (a["w"]*a["h"] + bw*bh - inter)

def golden_lines(items):
    """Merge golden text items into line boxes (born-digital goldens are per-run, not per-line)."""
    if not items: return []
    hs = sorted(i["bbox"]["h"] for i in items)
    med = hs[len(hs)//2]
    rows = []
    for it in sorted(items, key=lambda i: i["bbox"]["y"] + i["bbox"]["h"]/2):
        b = it["bbox"]; cy = b["y"] + b["h"]/2
        for r in rows:
            if abs(cy - r["cy"]) <= 0.5*med:
                r["items"].append(it)
                r["cy"] = sum(x["bbox"]["y"] + x["bbox"]["h"]/2 for x in r["items"]) / len(r["items"])
                break
        else:
            rows.append({"cy": cy, "items": [it]})
    out = []
    for r in rows:
        bs = [x["bbox"] for x in r["items"]]
        x0 = min(b["x"] for b in bs); y0 = min(b["y"] for b in bs)
        x1 = max(b["x"]+b["w"] for b in bs); y1 = max(b["y"]+b["h"] for b in bs)
        out.append({"text": " ".join(x["text"] for x in r["items"]), "bbox": {"x": x0, "y": y0, "w": x1-x0, "h": y1-y0}})
    return out

def run(fixture, dpi):
    p = subprocess.run([f"{ROOT}/scripts/run-harness.sh", "--image", f"{ROOT}/fixtures/{fixture}",
                        "--threads", "2"], capture_output=True, text=True)
    if p.returncode != 0:
        print(p.stderr[-1500:]); sys.exit(1)
    return json.loads(p.stdout)

def main():
    worst_ok = True
    for fixture, golden_name, dpi in FIXTURES:
        det = run(fixture, dpi)
        res = det["result"]
        gold = json.load(open(f"{ROOT}/fixtures/golden/{golden_name}.json"))
        g_items = gold["pages"][0]["text_items"]
        ref = " ".join(i["text"] for i in g_items)
        hyp = " ".join(l["text"] for l in res["lines"])
        c = cer(ref, hyp)
        # box IoU: match every golden box to its best line box
        boxes = [[l["bbox"]["x"], l["bbox"]["y"], l["bbox"]["w"], l["bbox"]["h"]] for l in res["lines"]]
        # IoU granularity: a scanned golden is already one item per line, so compare item to
        # line; a born-digital golden carries several text runs per line (147 runs for 36 lines),
        # so merge it into line boxes first. Using the wrong granularity scores box size, not
        # the detector.
        per_item = 0.5 <= len(g_items) / max(1, len(res["lines"])) <= 2.0
        g_ref = g_items if per_item else golden_lines(g_items)
        ious = [max((iou(g["bbox"], b) for b in boxes), default=0.0) for g in g_ref]
        miou = sum(ious) / len(ious)
        ok = c <= 0.05 and miou >= 0.80
        worst_ok &= ok
        print(f"{fixture:22s} CER={c:.3f} meanIoU={miou:.3f} lines={len(res['lines'])}/golden={len(g_ref)} "
              f"{'PASS' if ok else 'FAIL'}  timings={json.dumps({k: round(v) for k, v in res['timings'].items()})}")
        if c > 0.05:
            for l in res["lines"]:
                if l["text"]: print("    ", l["script"], repr(l["text"][:70]))
    print("\nRESULT:", "PASS" if worst_ok else "FAIL")
    sys.exit(0 if worst_ok else 1)

if __name__ == "__main__":
    main()
