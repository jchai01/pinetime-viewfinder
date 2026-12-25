#!/usr/bin/env python3
"""make_clip.py OUT.gray [PICTURES]: a made-up camera clip (176x240, 8-bit grey) for the tests: textured scenery that slides past."""
import sys
import numpy as np
W, H, WIDE = 176, 240, 512; r = np.random.default_rng(1); v = np.zeros((H, WIDE)); s, a = 64, 90.0
while s >= 2:
    g = (r.random((H // s + 2, WIDE // s)) - .5) * 2 * a; y, x = np.arange(H), np.arange(WIDE); fy, fx = (y % s / s)[:, None], x % s / s
    y, x, x1 = y // s, x // s, (x // s + 1) % (WIDE // s)
    v += (g[y][:, x] * (1 - fx) + g[y][:, x1] * fx) * (1 - fy) + (g[y + 1][:, x] * (1 - fx) + g[y + 1][:, x1] * fx) * fy; s //= 2; a *= .8
v = np.clip(120 + v, 0, 255).astype(np.uint8)
with open(sys.argv[1], "wb") as f:
    for i in range(int(sys.argv[2]) if len(sys.argv) > 2 else 300): f.write(np.roll(v, -2 * i, 1)[:, :W].tobytes())
