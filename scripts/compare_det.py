#!/usr/bin/env python3
"""Compare harness detections with the golden text items: recall + mean IoU."""
import json, subprocess, sys, os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FIXTURES = {"receipt-scan.png": 72.0, "scanned-table.jpg": 150.0}

def iou(a, b):
    ax0, ay0, ax1, ay1 = a["x"], a["y"], a["x"]+a["w"], a["y"]+a["h"]
    bx0, by0, bx1, by1 = b[0], b[1], b[0]+b[2], b[1]+b[3]
    ix, iy = max(ax0,bx0), max(ay0,by0)
    ax, ay = min(ax1,bx1), min(ay1,by1)
    if ax <= ix or ay <= iy: return 0.0
    inter = (ax-ix)*(ay-iy)
    union = a["w"]*a["h"] + b[2]*b[3] - inter
    return inter/union if union > 0 else 0.0

def run(fixture, dpi):
    out = subprocess.run([f"{ROOT}/scripts/run-harness.sh","--image",f"{ROOT}/fixtures/{fixture}",
                          "--dpi",str(dpi),"--threads","3","--det"],capture_output=True,text=True)
    if out.returncode != 0:
        print(out.stderr[-2000:]); sys.exit(1)
    return json.loads(out.stdout)

def main():
    for fixture, dpi in FIXTURES.items():
        det = run(fixture, dpi)
        golden = json.load(open(f"{ROOT}/fixtures/golden/{fixture.rsplit('.',1)[0]}.json"))
        gold = [i["bbox"] for i in golden["pages"][0]["text_items"]]
        boxes = det["boxes"]
        hits, ious = 0, []
        for g in gold:
            best = max((iou(g, b) for b in boxes), default=0.0)
            ious.append(best)
            if best >= 0.5: hits += 1
        mean_iou = sum(ious)/len(ious)
        print(f"{fixture:22s} golden={len(gold):3d} det={len(boxes):3d} "
              f"recall@0.5={hits/len(gold):.3f} meanIoU={mean_iou:.3f} "
              f"det_ms={det['timings'].get('det',0):.0f}")
        missing = sorted(ious)[:3]
        if hits < len(gold):
            print("   worst IoUs:", [round(x,2) for x in missing])

if __name__ == "__main__":
    main()
