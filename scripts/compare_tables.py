#!/usr/bin/env python3
"""Cell-text F1 of the LayoutNet port against the golden table cells (scanned-table.jpg)."""
import json, subprocess, sys, os, re, unicodedata

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

def norm(s):
    s = unicodedata.normalize("NFKC", s or "")
    return " ".join(s.split()).lower()

def tokens(s):
    return set(re.findall(r"[a-z0-9][a-z0-9.,$%-]*", norm(s)))

def main():
    p = subprocess.run([f"{ROOT}/scripts/run-harness.sh", "--image",
                        f"{ROOT}/fixtures/scanned-table.jpg", "--dpi", "150", "--threads", "2"],
                       capture_output=True, text=True)
    if p.returncode != 0:
        print(p.stderr[-1500:]); sys.exit(1)
    res = json.loads(p.stdout)["result"]
    gold = json.load(open(f"{ROOT}/fixtures/golden/scanned-table.json"))
    gtable = next(b for b in gold["pages"][0]["blocks"] if b["kind"] in ("merged_table", "table", "grid_fallback"))
    gold_cells = [norm(c) for row in gtable["rows"] for c in row if norm(c)]
    pred_cells = [norm(c) for t in res["tables"] for row in t for c in row if norm(c)]

    exact_hits = sum(1 for g in gold_cells if g in pred_cells)
    # fuzzy: a predicted cell covering >=80% of the golden cell's tokens (merges/splits allowed)
    def covered(g):
        gt = tokens(g)
        if not gt: return True
        return any(len(gt & tokens(pc)) >= 0.8 * len(gt) for pc in pred_cells)
    fuzzy_hits = sum(1 for g in gold_cells if covered(g))
    def used(pc):
        pt = tokens(pc)
        if not pt: return True
        return any(len(pt & tokens(g)) >= 0.8 * len(pt) for g in gold_cells)
    pred_used = sum(1 for pc in pred_cells if used(pc))

    prec = pred_used / max(1, len(pred_cells))
    rec = fuzzy_hits / max(1, len(gold_cells))
    f1 = 2 * prec * rec / max(1e-9, prec + rec)
    print(f"golden cells={len(gold_cells)} predicted={len(pred_cells)} tables={len(res['tables'])}")
    print(f"exact matches={exact_hits} ({exact_hits/max(1,len(gold_cells)):.3f}) "
          f"fuzzy recall={rec:.3f} precision={prec:.3f} F1={f1:.3f}")
    print(f"grid={len(res['tables'][0]) if res['tables'] else 0} rows x "
          f"{len(res['tables'][0][0]) if res['tables'] else 0} cols; "
          f"golden {len(gtable['rows'])} rows")
    print(f"layoutnet ms={res['timings'].get('layoutnet')}")
    print("RESULT:", "PASS" if f1 >= 0.85 else "FAIL")
    sys.exit(0 if f1 >= 0.85 else 1)

if __name__ == "__main__":
    main()
