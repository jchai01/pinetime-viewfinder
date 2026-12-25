#!/usr/bin/env python3
"""clip.py VIDEO OUT.gray: turns a phone video into the pictures the phone app would code (176x240, 8-bit grey).
The middle of the video is cut to 3:4, like a photo. Prints the frame rate."""
import os, sys
import cv2, numpy as np
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), ".."))
import viewfinder_test as vt
frames, fps = vt.load(sys.argv[1])
h, w = frames[0].shape
cw, ch = min(w, h * 3 // 4), min(h, w * 4 // 3); x, y = (w - cw) // 2, (h - ch) // 2
np.stack([cv2.resize(f[y:y + ch, x:x + cw], (176, 240), interpolation=cv2.INTER_AREA) for f in frames]).tofile(sys.argv[2])
print(round(fps, 3))
