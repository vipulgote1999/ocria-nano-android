#!/usr/bin/env python3
"""Throughput and per-stage timings for the harness, on-device, with a thread sweep."""
import json, subprocess, sys, os, statistics

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIXTURES = [("receipt-scan.png", 72.0), ("scanned-table.jpg", 150.0), ("sample-page1.png", 250.0)]
REPS = 3

def run(fixture, dpi, threads):
    p = subprocess.run([f"{ROOT}/scripts/run-harness.sh", "--image", f"{ROOT}/fixtures/{fixture}",
                        "--dpi", str(dpi), "--threads", str(threads)], capture_output=True, text=True)
    if p.returncode != 0:
        print(p.stderr[-800:]); sys.exit(1)
    return json.loads(p.stdout)["result"]

def main():
    out = {"fixtures": {}, "thread_sweep": {}}
    for fixture, dpi in FIXTURES:
        reps = [run(fixture, dpi, 2) for _ in range(REPS)]
        stages = {}
        for k in ("render", "det", "crop", "router", "recognize", "project", "layoutnet"):
            vals = [r["timings"].get(k, 0.0) for r in reps]
            stages[k] = round(statistics.median(vals), 1)
        total = sum(stages.values())
        out["fixtures"][fixture] = {
            "lines": len(reps[0]["lines"]), "tables": len(reps[0]["tables"]),
            "stages_ms": stages, "total_ms": round(total, 1),
            "pages_per_s": round(1000.0 / total, 2) if total else None,
            "load_models_ms": round(statistics.median([r["timings"].get("load_models", 0) for r in reps]), 1),
        }
        print(f"{fixture:22s} {total:7.0f} ms  {1000/total:5.2f} pages/s  {json.dumps(stages)}")

    print("\nthread sweep (receipt-scan.png):")
    for th in (1, 2, 4):
        rep = run("receipt-scan.png", 72.0, th)
        t = rep["timings"]
        total = sum(t.get(k, 0.0) for k in ("render", "det", "crop", "router", "recognize", "project", "layoutnet"))
        out["thread_sweep"][th] = {"total_ms": round(total, 1), "det_ms": round(t.get("det", 0), 1)}
        print(f"  threads={th}: total {total:6.0f} ms  det {t.get('det',0):6.0f} ms")

    os.makedirs(f"{ROOT}/reports", exist_ok=True)
    with open(f"{ROOT}/reports/bench.json", "w") as fh:
        json.dump(out, fh, indent=1)
    print("\nwrote reports/bench.json")

if __name__ == "__main__":
    main()
