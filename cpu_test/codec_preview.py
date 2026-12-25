"""codec_preview.py CLIP OUTDIR: raw vs the new codec on a 30 KB/s link, CPU half free, screen limit applied."""
import subprocess, sys, tempfile
import cv2, numpy as np
import cpu_test as c
vt = c.vt
LINK, P = 30e3, 480
frames, fps = vt.load(sys.argv[1])
frames = frames[[int(k * fps / c.FPS) for k in range(int(len(frames) / fps * c.FPS))]]
for s, (w, h, cw, _) in c.SIZES.items():
    c.SRC[s] = np.stack([c.fit(f, w, h, cw) for f in frames])
c.TMP = tempfile.mkdtemp()
subprocess.run(["gcc", "-O3", "-march=native", "-w", "-DENCODER", "-shared", "-fPIC", c.HERE + "/vfcodec.c", "-o", c.TMP + "/libvf.so", "-lm"], check=True)
raw = np.rint(c.SRC["72x120"] / 17.).astype(np.uint8) * 17
a, da = c.vf("72x120", 1, 32)
b, db = c.vf("136x240", 0, 72)
n = len(frames)
# (label, pictures, bytes, cpu seconds per frame with half the CPU: fitted from cpu_results.json)
panels = [("72x120 raw 16 greys", raw, [4328] * n, lambda x: .005),
          ("72x120 new codec, motion", da, [len(x) + 8 for x in a], lambda x: 2 * (0.6e6 + 860 * x) / 64e6),
          ("136x240 new codec, no motion", db, [len(x) + 8 for x in b], lambda x: 2 * (1.15e6 + 930 * x) / 64e6)]
shown = []
for name, pics, size, cpu in panels:
    t, i, log = 0., 0, []
    while i < n:
        t = max(t, i / c.FPS) + max(size[i] / LINK, cpu(size[i]), .069)   # overlapped stages
        log.append((t, i)); 
        # every coded frame must be sent if motion is used; otherwise skip to the newest
        i = i + 1 if "motion" in name and "no motion" not in name else max(i + 1, int(t * c.FPS))
    late = max(t - i / c.FPS for t, i in log)
    print(name, "| shown fps", round(len(log) / (n / c.FPS), 1), "of 10 | mean bytes", round(np.mean(size)), "| worst delay s", round(late, 2))
    shown.append(log)
out, W = [], P * 9 // 16 + 10
for k in range(n * 3):
    img = np.zeros((P + 26, 3 * W), np.uint8)
    for j, ((name, pics, _, _), log) in enumerate(zip(panels, shown)):
        i = [x for t, x in log if t <= k / 30]
        vt.text(img, name, j * W + 4, 17, .42)
        if i:
            f = pics[i[-1]]; cw = {72: 68, 136: 135}[f.shape[1]]; x = (f.shape[1] - cw) // 2
            img[26:, j * W:j * W + W - 10] = cv2.resize(f[:, x:x + cw], (W - 10, P), interpolation=cv2.INTER_NEAREST)
    out.append(img)
vt.write_video(sys.argv[2] + "/codec_preview.mp4", out, 30)
cv2.imwrite(sys.argv[2] + "/codec_stills.png", np.vstack([out[60], out[400], out[-20]]))
