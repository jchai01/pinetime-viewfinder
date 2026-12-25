#!/usr/bin/env python3
"""Offline test: is a low-res grey stream good enough / small enough for a PineTime?

    python3 viewfinder_test.py CLIP.mp4 [-o results]

Needs ffmpeg, numpy, opencv-python. Writes results.csv, results.json, preview.mp4,
watchsize.mp4 and stills.png. Link speeds and all watch-side numbers are estimates.
KB = 1000 bytes.
"""
import argparse, csv, json, os, struct, subprocess
from multiprocessing import Pool
import cv2
import numpy as np

SPEEDS = [30, 50, 100, 170]          # KB/s, estimates
TABLE_FPS = 5                        # frame spacing used for the bytes-per-frame table
KEY_S = 1.0                          # full key frame interval
HDR = 8                              # type, format, seq, w, h, flags, length(2)
# name: (mode, w, h). "fit" = whole frame; side bars are not transmitted.
GEOMS = {"crop120": ("crop", 120, 120), "crop80": ("crop", 80, 80),
         "fit120": ("fit", 120, 120), "fit80": ("fit", 80, 80)}
VARIANTS = ["g16", "g16dith", "bw", "edge"]
BAYER4 = np.array([[0, 8, 2, 10], [12, 4, 14, 6], [3, 11, 1, 9], [15, 7, 13, 5]])
BAYER8 = np.block([[4 * BAYER4, 4 * BAYER4 + 2], [4 * BAYER4 + 3, 4 * BAYER4 + 1]])

FRAMES = None   # (n, H, W) uint8 grey, upright, shared with workers by fork
FPS = None
SMALL = {}      # geom -> resized grey frames


# ---------- input ----------
def load(path, height=960):
    """Decode to upright full-range grey; ffmpeg applies the phone's rotation flag."""
    info = json.loads(subprocess.check_output(
        ["ffprobe", "-v", "error", "-select_streams", "v:0", "-show_streams", "-of", "json", path]))
    s = info["streams"][0]
    w, h = s["width"], s["height"]
    rot = abs(int(s.get("tags", {}).get("rotate", 0)))
    for sd in s.get("side_data_list", []):
        rot = abs(int(sd.get("rotation", rot)))
    if rot in (90, 270):
        w, h = h, w
    W, H = round(w * height / h / 2) * 2, height
    n, d = map(int, s["avg_frame_rate"].split("/"))
    raw = subprocess.check_output(
        ["ffmpeg", "-v", "error", "-i", path, "-map", "0:v:0", "-vsync", "0", "-vf",
         f"scale={W}:{H}:flags=area:out_range=pc,format=gray", "-f", "rawvideo", "-"])
    return np.frombuffer(raw, np.uint8).reshape(-1, H, W), n / d


def shrink(img, geom):
    mode, w, h = GEOMS[geom]
    H, W = img.shape
    if mode == "crop":
        s = min(H, W)
        y, x = (H - s) // 2, (W - s) // 2
        return cv2.resize(img[y:y + s, x:x + s], (w, h), interpolation=cv2.INTER_AREA)
    k = min(w / W, h / H)
    cw, ch = round(W * k), round(H * k)
    small = cv2.resize(img, (cw, ch), interpolation=cv2.INTER_AREA)
    pw, ph = -(-cw // 8) * 8, -(-ch // 8) * 8      # pad to whole 8x8 blocks
    out = np.zeros((ph, pw), np.uint8)
    y, x = (ph - ch) // 2, (pw - cw) // 2
    out[y:y + ch, x:x + cw] = small
    return out


def quantise(g, variant):
    """-> pixel codes: 0..15 for greys, 0..1 for 1-bit."""
    h, w = g.shape
    f = g.astype(np.float32) / 255
    if variant == "g16":
        return np.rint(f * 15).astype(np.uint8)
    if variant == "g16dith":
        t = np.tile((BAYER4 + .5) / 16, (h // 4 + 1, w // 4 + 1))[:h, :w]
        return np.clip(np.floor(f * 15 + t), 0, 15).astype(np.uint8)
    if variant == "bw":
        t = np.tile((BAYER8 + .5) / 64, (h // 8 + 1, w // 8 + 1))[:h, :w]
        return (f > t).astype(np.uint8)
    return (cv2.Canny(g, 60, 140) > 0).astype(np.uint8)


# ---------- codecs (each has a decoder; round trips are checked) ----------
def pack(a, bits):
    a = a.reshape(-1)
    return (a[0::2] << 4 | a[1::2]) if bits == 4 else np.packbits(a)


def unpack(b, bits):
    if bits == 1:
        return np.unpackbits(b)
    return np.stack([b >> 4, b & 15], 1).reshape(-1)


def rle(b):
    """PackBits: control 0..127 = n+1 literals, 129..255 = repeat next byte 257-n times."""
    if len(b) == 0:
        return b""
    data = b.tobytes()
    edges = np.flatnonzero(np.diff(b)) + 1
    starts = np.concatenate([[0], edges])
    lens = np.diff(np.concatenate([starts, [len(b)]]))
    keep = lens >= 3
    out, lit = bytearray(), 0

    def flush(a, z):
        while a < z:
            n = min(128, z - a)
            out.append(n - 1)
            out.extend(data[a:a + n])
            a += n
    for s, n in zip(starts[keep].tolist(), lens[keep].tolist()):
        flush(lit, s)
        lit = s + n
        while n > 1:
            k = min(128, n)
            out.append(257 - k)
            out.append(data[s])
            n -= k
        if n:
            lit -= 1
    flush(lit, len(data))
    return bytes(out)


def unrle(d):
    out, i = bytearray(), 0
    while i < len(d):
        c = d[i]
        if c < 128:
            out += d[i + 1:i + 2 + c]
            i += c + 2
        else:
            out += d[i + 1:i + 2] * (257 - c)
            i += 2
    return np.frombuffer(bytes(out), np.uint8)


def to_blocks(q):
    h, w = q.shape
    return q.reshape(h // 8, 8, w // 8, 8).swapaxes(1, 2).reshape(-1, 64)


def from_blocks(b, shape):
    h, w = shape
    return b.reshape(h // 8, w // 8, 8, 8).swapaxes(1, 2).reshape(h, w)


def encode(q, grey, prev, enc, bits):
    """Payload after the frame header. prev=None means key frame."""
    if enc == "raw":
        return pack(q, bits).tobytes()
    if enc == "rle":
        return rle(pack(q, bits))
    if enc == "blocks":
        x = to_blocks(q if prev is None else q ^ prev)
        ch = x.any(1) if prev is not None else np.ones(len(x), bool)
        return np.packbits(ch).tobytes() + rle(pack(x[ch], bits))
    ok, j = cv2.imencode(".jpg", grey, [cv2.IMWRITE_JPEG_QUALITY, int(enc[4:])])
    return j.tobytes()


def decode(p, prev, enc, bits, shape):
    if enc == "raw":
        return unpack(np.frombuffer(p, np.uint8), bits).reshape(shape)
    if enc == "rle":
        return unpack(unrle(p), bits).reshape(shape)
    n = shape[0] * shape[1] // 64
    m = (n + 7) // 8
    ch = np.unpackbits(np.frombuffer(p[:m], np.uint8))[:n].astype(bool)
    x = np.zeros((n, 64), np.uint8)
    x[ch] = unpack(unrle(p[m:]), bits).reshape(-1, 64)
    x = from_blocks(x, shape)
    return x if prev is None else x ^ prev


# ---------- measurement ----------
def frame_at(t):
    return min(int(t * FPS), len(FRAMES) - 1)


def table_run(geom, variant, enc):
    """Bytes per frame at a fixed 5 fps, lossless round trip checked on every frame."""
    bits = 4 if variant.startswith("g16") else 1
    sizes, prev, last_key = [], None, -9
    for k in range(int(len(FRAMES) / FPS * TABLE_FPS)):
        t = k / TABLE_FPS
        g = SMALL[geom][frame_at(t)]
        q = quantise(g, variant)
        if t - last_key >= KEY_S - 1e-6:
            prev, last_key = None, t
        p = encode(q, g, prev, enc, bits)
        if not enc.startswith("jpeg"):
            assert np.array_equal(decode(p, prev, enc, bits, q.shape), q), (geom, variant, enc)
        prev = q
        sizes.append(HDR + len(p))
    return np.array(sizes)


def simulate(geom, variant, enc, speed):
    """Closed loop: when the link frees up, send the newest camera frame.
    So deltas grow as fps falls, as they would for real. -> [(capture_t, shown_t, frame)]"""
    bits = 4 if variant.startswith("g16") else 1
    dur, t, last, prev, last_key, log = len(FRAMES) / FPS, 0., -1, None, -9, []
    while t < dur - .02:
        i = frame_at(t)
        if i == last:
            t = (last + 1) / FPS + 1e-6
            continue
        g = SMALL[geom][i]
        q = quantise(g, variant)
        if t - last_key >= KEY_S:
            prev, last_key = None, t
        n = HDR + len(encode(q, g, prev, enc, bits))
        done = t + n / (speed * 1000)
        log.append((t, done, i))
        t, last, prev = done, i, q
    return log


def work(cfg):
    geom, variant, enc = cfg
    s = table_run(*cfg)
    p95 = float(np.percentile(s, 95))
    row = dict(geom=geom, size="x".join(map(str, SMALL[geom][0].shape[::-1])), variant=variant,
               enc=enc, mean=round(float(s.mean())), p95=round(p95), max=int(s.max()))
    for v in SPEEDS:
        log = simulate(*cfg, v)
        row[f"fps_p95@{v}"] = round(min(FPS, v * 1000 / p95), 1)
        row[f"fps_sim@{v}"] = round(len(log) / (len(FRAMES) / FPS), 1)
    row["pass_5fps@50"] = row["fps_p95@50"] >= 5
    return row


# ---------- preview ----------
def render(geom, variant, enc, i, px):
    """What the watch would show, as a px-square image (nearest-neighbour stretch)."""
    g = SMALL[geom][i]
    if enc.startswith("jpeg"):
        im = cv2.imdecode(np.frombuffer(encode(None, g, None, enc, 4), np.uint8), 0)
    else:
        im = quantise(g, variant) * (17 if variant.startswith("g16") else 255)
    side = GEOMS[geom][2]
    sq = np.zeros((side, side), np.uint8)
    x = (side - im.shape[1]) // 2
    sq[:, x:x + im.shape[1]] = im
    big = cv2.resize(sq, (240, 240), interpolation=cv2.INTER_NEAREST)
    if px == 240:
        return big
    return cv2.resize(big, (px, px), interpolation=cv2.INTER_AREA if px < 240 else cv2.INTER_NEAREST)


PANELS = [("fit120", "g16", "raw"), ("crop120", "g16", "raw"), ("crop120", "g16dith", "raw"),
          ("fit120", "bw", "raw"), ("fit120", "edge", "rle"), ("fit120", "g16", "jpeg50")]


def write_video(path, frames, fps):
    h, w = frames[0].shape
    p = subprocess.Popen(["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "gray", "-s",
                          f"{w}x{h}", "-r", str(fps), "-i", "-", "-c:v", "libx264", "-crf", "16",
                          "-pix_fmt", "yuv420p", path], stdin=subprocess.PIPE)
    for f in frames:
        p.stdin.write(f.tobytes())
    p.stdin.close()
    if p.wait():
        raise SystemExit("ffmpeg failed writing " + path)


def text(img, s, x, y, scale=.45):
    cv2.putText(img, s, (x, y), cv2.FONT_HERSHEY_SIMPLEX, scale, 255, 1, cv2.LINE_AA)


def preview(out, speed):
    logs = [simulate(*p, speed) for p in PANELS]
    dur = len(FRAMES) / FPS
    big, small = [], []
    BIG, MINI, FS = 360, 88, 30       # 88 px = 2.3 cm on a 96-dpi monitor
    for k in range(int(dur * FS)):
        t = k / FS
        sheet = np.zeros((2 * (BIG + 26), 3 * (BIG + 8)), np.uint8)
        strip = np.zeros((MINI + 8, 6 * (MINI + 8)), np.uint8)
        for j, (p, log) in enumerate(zip(PANELS, logs)):
            shown = [i for _, done, i in log if done <= t]   # includes transfer time
            y, x = (j // 3) * (BIG + 26), (j % 3) * (BIG + 8)
            text(sheet, f"{' '.join(p)}  {len(log) / dur:.1f} fps @ {speed} KB/s", x + 4, y + 17)
            if shown:
                sheet[y + 24:y + 24 + BIG, x:x + BIG] = render(*p, shown[-1], BIG)
                strip[4:4 + MINI, j * (MINI + 8) + 4:j * (MINI + 8) + 4 + MINI] = render(*p, shown[-1], MINI)
        big.append(sheet)
        small.append(strip)
    write_video(f"{out}/preview.mp4", big, FS)
    write_video(f"{out}/watchsize.mp4", small, FS)


def stills(out):
    """Every panel at 8 evenly spaced moments."""
    idx = np.linspace(0, len(FRAMES) - 1, 8).astype(int)
    rows = []
    for p in PANELS:
        row = np.hstack([render(*p, i, 240) for i in idx])
        text(row, " ".join(p), 4, 14)
        rows.append(row)
    cv2.imwrite(f"{out}/stills.png", np.vstack(rows))


def main():
    global FRAMES, FPS
    ap = argparse.ArgumentParser()
    ap.add_argument("clip")
    ap.add_argument("-o", "--out", default="results")
    ap.add_argument("--preview-speed", type=int, default=50, help="KB/s")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    cv2.setNumThreads(1)
    FRAMES, FPS = load(a.clip)
    for g in GEOMS:
        SMALL[g] = np.stack([shrink(f, g) for f in FRAMES])
    print(f"{len(FRAMES)} frames, {FPS:.2f} fps, {FRAMES.shape[2]}x{FRAMES.shape[1]} working size")

    cfgs = [(g, v, e) for g in GEOMS for v in VARIANTS for e in ("raw", "rle", "blocks")]
    cfgs += [(g, "g16", e) for g in GEOMS for e in ("jpeg30", "jpeg50")]  # from 8-bit grey
    with Pool(max(1, (os.cpu_count() or 2) - 2)) as pool:
        prev = pool.apply_async(preview, (a.out, a.preview_speed))
        rows = pool.map(work, cfgs, chunksize=1)
        prev.get()
    stills(a.out)

    draw = {f"{n}x{n}@{b}bit": round(8e6 / (n * n * b), 1) for n in (120, 240) for b in (16, 12)}
    with open(f"{a.out}/results.csv", "w", newline="") as f:
        w = csv.DictWriter(f, rows[0].keys())
        w.writeheader()
        w.writerows(rows)
    json.dump({"clip": os.path.basename(a.clip), "screen_draw_fps_limit": draw, "rows": rows},
              open(f"{a.out}/results.json", "w"), indent=1)
    print("screen draw limit, fps:", draw)
    cols = ["geom", "size", "variant", "enc", "mean", "p95", "max"] + \
           [f"fps_p95@{v}" for v in SPEEDS] + ["fps_sim@50", "pass_5fps@50"]
    print(" | ".join(cols))
    for r in rows:
        print(" | ".join(str(r[c]) for c in cols))


if __name__ == "__main__":
    main()
