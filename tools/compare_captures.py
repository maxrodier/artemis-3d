#!/usr/bin/env python3
"""compare_captures.py <reference.png> <artemis.png> <outprefix>

Compares matched-pose display-encoded captures. Prints per-channel mean absolute
difference, luminance percentiles, and approximate edge overlap; writes
<outprefix>-side.png and <outprefix>-diff.png.
"""
import sys
import numpy as np
from PIL import Image

LUMA = np.array([0.2126, 0.7152, 0.0722], dtype=np.float32)


def load(path):
    return np.asarray(Image.open(path).convert("RGB"), dtype=np.uint8)


def edges(rgb, threshold=28.0):
    gray = rgb @ LUMA
    gx = np.zeros_like(gray)
    gy = np.zeros_like(gray)
    gx[:, 1:-1] = gray[:, 2:] - gray[:, :-2]
    gy[1:-1, :] = gray[2:, :] - gray[:-2, :]
    return (gx * gx + gy * gy) > threshold * threshold


def dilate(mask, radius=2):
    out = np.zeros_like(mask)
    for dy in range(-radius, radius + 1):
        for dx in range(-radius, radius + 1):
            ys = slice(max(0, dy), mask.shape[0] + min(0, dy))
            xs = slice(max(0, dx), mask.shape[1] + min(0, dx))
            yt = slice(max(0, -dy), mask.shape[0] + min(0, -dy))
            xt = slice(max(0, -dx), mask.shape[1] + min(0, -dx))
            out[yt, xt] |= mask[ys, xs]
    return out


def overlap(a, b):
    return float((a & dilate(b)).sum() / max(1, a.sum()))


def percentiles(rgb):
    lum = rgb.astype(np.float32) @ LUMA
    return np.percentile(lum, [5, 25, 50, 75, 95])


def main():
    if len(sys.argv) != 4:
        print(__doc__.strip())
        return 2
    ref = load(sys.argv[1])
    ours = load(sys.argv[2])
    out = sys.argv[3]
    if ref.shape != ours.shape:
        print(f"SIZE MISMATCH reference={ref.shape[1]}x{ref.shape[0]} artemis={ours.shape[1]}x{ours.shape[0]}")
        return 1

    diff = np.abs(ref.astype(np.int16) - ours.astype(np.int16)).astype(np.uint8)
    mad = diff.reshape(-1, 3).mean(axis=0)
    print(f"mean abs diff R={mad[0]:.1f} G={mad[1]:.1f} B={mad[2]:.1f} (0-255)")
    print("luminance pct 5/25/50/75/95 ref " + np.array2string(percentiles(ref), precision=1, separator=','))
    print("luminance pct 5/25/50/75/95 ours " + np.array2string(percentiles(ours), precision=1, separator=','))
    print("mean rgb ref  " + np.array2string(ref.reshape(-1, 3).mean(axis=0), precision=1, separator=','))
    print("mean rgb ours " + np.array2string(ours.reshape(-1, 3).mean(axis=0), precision=1, separator=','))

    er, eo = edges(ref.astype(np.float32)), edges(ours.astype(np.float32))
    print(f"edge pixels reference={er.sum()} artemis={eo.sum()}")
    print(f"edge overlap reference->artemis {overlap(er, eo):.2f}  artemis->reference {overlap(eo, er):.2f}")

    h, w = ref.shape[:2]
    side = Image.new("RGB", (w * 2 + 8, h))
    side.paste(Image.fromarray(ref), (0, 0))
    side.paste(Image.fromarray(ours), (w + 8, 0))
    side.save(out + "-side.png")
    Image.fromarray(np.minimum(diff.astype(np.uint16) * 3, 255).astype(np.uint8)).save(out + "-diff.png")
    print("wrote", out + "-side.png", "and", out + "-diff.png")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
