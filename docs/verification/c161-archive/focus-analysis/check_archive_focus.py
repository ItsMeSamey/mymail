"""Inspect existing Archive host PNGs. Read-only. Prints JSON; exits 1 for weak edges."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from PIL import Image, ImageChops

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("frames", type=Path)
parser.add_argument("--reference", type=Path, help="Compare matching passive controls to an earlier capture")
args = parser.parse_args()

def phases(root, mode):
    data = json.loads((root / mode / "geometry.json").read_text())
    return {f["phase"]: f for f in data["frames"]}

def png(root, mode, phase):
    path = root / mode / f"{phase}.png"
    with Image.open(path) as raw:
        assert raw.size == (320, 480) and raw.convert("RGBA").getextrema()[3] == (255, 255)
        return raw.convert("RGB"), hashlib.sha256(path.read_bytes()).hexdigest()

def bounds(frame, name):
    box = frame[name]
    assert box["bounds"] == box["paintViewport"], f"{name} not fully visible: {box}"
    return tuple(map(int, re.findall(r"-?\d+", box["bounds"])))

def linear(v):
    v /= 255
    return v / 12.92 if v <= 0.04045 else ((v + 0.055) / 1.055) ** 2.4

lut = [linear(x) for x in range(256)]

def light(rgb):
    return .2126 * lut[rgb[0]] + .7152 * lut[rgb[1]] + .0722 * lut[rgb[2]]

def contrast(a, b):
    return (max(a, b) + .05) / (min(a, b) + .05)

def measure(unfocused, focused, box):
    width, height = box[2] - box[0], box[3] - box[1]
    off, on = [list(map(light, im.crop(box).getdata())) for im in (unfocused, focused)]
    xs = range(width // 4, width - width // 4)
    matches = []
    for upper in (True, False):
        def row(depth):
            return depth if upper else height - 1 - depth
        count = 0
        for x in xs:
            interior = on[row(height // 4) * width + x]
            run = 0
            for depth in range(max(2, height // 8)):
                i = row(depth) * width + x
                if contrast(off[i], on[i]) >= 3 and contrast(on[i], interior) >= 3:
                    run += 1
                    if run == 2:
                        count += 1
                        break
                else:
                    run = 0
        matches.append(count)
    ratios = [contrast(a, b) for a, b in zip(off, on)]
    return {"bounds": box, "peakContrast": max(ratios), "pixelsAt3To1": sum(v >= 3 for v in ratios),
            "sampledColumns": len(xs), "topBottomQualifyingColumns": matches, "pass": min(matches) >= .8 * len(xs)}

results = {}
for mode in ("light", "dark"):
    data = phases(args.frames, mode)
    order = ("done-focused", "reverse-to-create", "forward-to-done")
    assert [data[s]["focus"] for s in order] == ["Done", "Create", "Done"]
    images, hashes = zip(*(png(args.frames, mode, phase) for phase in order))
    first, second, third = images
    sample = {"pngSha256": dict(zip(order, hashes))}
    for name in ("create", "done"):
        regions = [bounds(data[s], name) for s in order]
        assert len(set(regions)) == 1
        box = regions[0]
        assert ImageChops.difference(first.crop(box), third.crop(box)).getbbox() is None, "Focus paint didn't restore"
        sample[name] = measure(first, second, box) if name == "create" else measure(second, third, box)
    results[mode] = sample

# Compare disabled and touch-unfocused paint only for exactly matched geometry and state.
if args.reference:
    passive = []
    for mode, phase in (("light", "save-pending"), ("dark", "save-pending"),
                        ("light-touch", "touch-save-pending"), ("light-touch", "save-error-bottom")):
        pair = [phases(root, mode)[phase] for root in (args.reference, args.frames)]
        for name in ("done", "create"):
            for key in ("focus", "touchMode", "saving", "outerY", "innerY", name):
                assert pair[0][key] == pair[1][key], f"Unmatched {mode}/{phase}/{key}"
            box = bounds(pair[0], name)
            imgs = [png(root, mode, phase)[0].crop(box) for root in (args.reference, args.frames)]
            passive.append({"mode": mode, "phase": phase, "action": name,
                            "identical": ImageChops.difference(*imgs).getbbox() is None})
    results["matchedPassiveControls"] = passive
passed = all(results[m][a]["pass"] for m in ("light", "dark") for a in ("create", "done"))
passed &= all(v["identical"] for v in results.get("matchedPassiveControls", []))
print(json.dumps(dict(results, passed=passed), indent=2))
raise SystemExit(0 if passed else 1)
