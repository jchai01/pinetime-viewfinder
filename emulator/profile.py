#!/usr/bin/env python3
"""profile.py FIRMWARE.elf PROFILE: CPU time per function, from a run with VFEMU_PROFILE=PROFILE set."""
import array, bisect, os, subprocess, sys
nm = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../firmware/tools/gcc-arm-none-eabi-10.3-2021.10/bin/arm-none-eabi-nm")
syms = sorted((int(a, 16) & ~1, n) for a, t, n in (l.split(None, 2) for l in subprocess.check_output([nm, "-C", sys.argv[1]], text=True).splitlines() if len(l.split(None, 2)) == 3) if t in "tTwW")
at, prof, by = [a for a, _ in syms], array.array("I", open(sys.argv[2], "rb").read()), {}
for i, c in enumerate(prof):
    if c:
        n = syms[bisect.bisect_right(at, i * 2) - 1][1].strip()
        by[n] = by.get(n, 0) + c
total = sum(by.values())
for n, c in sorted(by.items(), key=lambda x: -x[1])[:22]:
    print(f"{100 * c / total:5.1f}%  {n}")
