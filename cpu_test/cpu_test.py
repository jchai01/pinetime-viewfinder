#!/usr/bin/env python3
"""Compression vs quality for watch-sized codecs, and emulated Cortex-M4 decode cost.

    python3 cpu_test.py CLIP.mp4 [-o out]     needs numpy, opencv, unicorn, capstone, pyelftools,
                                              ffmpeg, gcc, clang and an ld.lld / rust-lld
Cycle counts are a model (instruction timings from Arm's Cortex-M4 manual, zero-wait flash),
not a measurement on a watch.
"""
import argparse, bisect, ctypes, glob, json, os, subprocess, sys, tempfile
from collections import Counter
from concurrent.futures import ProcessPoolExecutor
import cv2
import numpy as np
HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))
import viewfinder_test as vt

FPS, MHZ = 10, 64
SIZES = {"72x120": (72, 120, 68, 4), "96x160": (96, 160, 90, 3), "136x240": (136, 240, 135, 2)}  # w,h,content w,scale*2
SRC, REF, TMP = {}, None, None


def fit(img, w, h, cw):
    out = np.zeros((h, w), np.uint8)
    x = (w - cw) // 2
    out[:, x:x + cw] = cv2.resize(img, (cw, h), interpolation=cv2.INTER_AREA)
    return out


def screen_psnr(dec, size):
    """Quality as seen on the 240-line screen, against the 135x240 source."""
    w, h, cw, _ = SIZES[size]
    x = (w - cw) // 2
    e = [np.mean((cv2.resize(d[:, x:x + cw], (135, 240), interpolation=cv2.INTER_NEAREST).astype(float) - r) ** 2)
         for d, r in zip(dec, REF)]
    return 10 * np.log10(255 ** 2 / np.mean(e))


def own_psnr(dec, size):
    return 10 * np.log10(255 ** 2 / np.mean((dec.astype(float) - SRC[size]) ** 2))


def lib():
    L = ctypes.CDLL(f"{TMP}/libvf.so")
    L.enc_new.restype = L.dec_new.restype = L.dec_buf.restype = ctypes.c_void_p
    return L


def vf(size, inter, q):
    w, h = SIZES[size][:2]
    L = lib()
    e, d = ctypes.c_void_p(L.enc_new(w, h, inter)), ctypes.c_void_p(L.dec_new(w, h, inter))
    buf, out, chk = ctypes.create_string_buffer(400000), np.zeros((h, w), np.uint8), np.zeros((h, w), np.uint8)
    streams, dec = [], []
    p = ctypes.c_void_p
    for i, f in enumerate(SRC[size]):
        n = L.enc_frame(e, f.ctypes.data_as(p), int(i % FPS == 0), q, buf)
        L.dec_frame(d, buf.raw[:n], n, out.ctypes.data_as(p))
        L.enc_copy(e, chk.ctypes.data_as(p))
        y = 0 if inter else h - 16
        assert np.array_equal(out[y:], chk[y:]), ("decoder mismatch", size, inter, q, i)
        streams.append(buf.raw[:n])
        dec.append(out.copy())
    return streams, np.array(dec)


def segments(job):
    """Four one-second segments for the emulator, one holding the largest frame, plus the
    host decoder's final buffer for each, to check the emulated decoder against."""
    size, inter, q = job
    st, _ = vf(size, inter, q)
    top = int(np.argmax([len(x) for x in st])) // FPS
    w, h = SIZES[size][:2]
    L, p, out = lib(), ctypes.c_void_p, []
    for k in sorted({2, 10, 22, top}):
        seg, d, pic = st[k * FPS:(k + 1) * FPS], p(L.dec_new(w, h, inter)), np.zeros((h, w), np.uint8)
        for x in seg:
            L.dec_frame(d, x, len(x), pic.ctypes.data_as(p))
        out.append((seg, ctypes.string_at(L.dec_buf(d), w * (h + 25 if inter else 16))))
    return out


def jpeg(size, q):
    n, dec = [], []
    for f in SRC[size]:
        j = cv2.imencode(".jpg", f, [cv2.IMWRITE_JPEG_QUALITY, q])[1]
        dec.append(cv2.imdecode(j, 0))
        b = j.tobytes()
        n.append(len(b) - b.index(b"\xff\xda") - 12)    # fixed tables would live on the watch
    return n, np.array(dec)


def x264(size, crf):
    w, h = SIZES[size][:2]
    fn = f"{TMP}/{size}_{crf}.mkv"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "rawvideo", "-pix_fmt", "gray", "-s", f"{w}x{h}", "-r", str(FPS),
                    "-i", "-", "-c:v", "libx264", "-preset", "veryslow", "-tune", "zerolatency", "-g", str(FPS), "-keyint_min", str(FPS),
                    "-crf", str(crf), "-vf", "scale=in_range=pc:out_range=pc", "-pix_fmt", "yuvj420p", fn], input=SRC[size].tobytes(), check=True)
    s = subprocess.check_output(["ffprobe", "-v", "error", "-show_entries", "packet=size", "-of", "csv=p=0", fn]).split()
    raw = subprocess.check_output(["ffmpeg", "-nostdin", "-v", "error", "-i", fn, "-vf", "extractplanes=y", "-f", "rawvideo", "-pix_fmt", "gray", "-"])
    d = np.frombuffer(raw, np.uint8).reshape(-1, h, w)
    return [int(x.strip(b",")) for x in s], d


def rd(job):
    kind, size, q = job
    if kind == "raw16":
        d = np.rint(SRC[size] / 17.).astype(np.uint8) * 17
        n = [d[0].size // 2] * len(d)
    elif kind == "jpeg":
        n, d = jpeg(size, q)
    elif kind == "x264":
        n, d = x264(size, q)
    else:
        s, d = vf(size, int(kind == "inter"), q)
        n = [len(x) for x in s]
    n = np.array(n) + vt.HDR
    return dict(kind=kind, size=size, q=q, mean=round(float(n.mean())), p95=round(float(np.percentile(n, 95))), max=int(n.max()),
                psnr=round(float(own_psnr(d, size)), 2), screen_psnr=round(float(screen_psnr(d, size)), 2))


# ---------- Cortex-M4 emulation ----------
def cost(ins):
    """(cycles, extra if taken). Unknown or variable cases are rounded up."""
    m = ins.mnemonic.split(".")[0]
    ops = ins.op_str
    if m.startswith(("ldm", "stm", "push", "pop", "vpush", "vpop", "vldm", "vstm")):
        n = 0
        for part in ops[ops.index("{") + 1:ops.index("}")].split(","):
            part = part.strip()
            n += 1 if "-" not in part else int(part.split("-")[1][1:]) - int(part.split("-")[0][1:]) + 1
        n *= 2 if "d" in ops[ops.index("{"):] else 1
        return 1 + n + (3 if "pc" in ops else 0), 0
    if m.startswith(("ldrd", "strd")): return 3, 0
    if m.startswith("ldr"): return 2 + (3 if ops.startswith("pc") else 0), 0
    if m.startswith("str"): return 2, 0
    if m.startswith(("sdiv", "udiv")): return 12, 0
    if m.startswith(("tbb", "tbh")): return 5, 0
    if m in ("cbz", "cbnz") or (m[0] == "b" and not m.startswith(("bic", "bfi", "bfc"))): return 1, 3
    if m.startswith("v"): return 3, 0
    return 1, 0


def build(size, inter):
    w, h, _, sc = SIZES[size]
    o = f"{TMP}/{size}_{inter}"
    subprocess.run(["clang", "--target=thumbv7em-none-eabihf", "-mcpu=cortex-m4", "-O2", "-ffreestanding", f"-DMAXW={w}",
                    f"-DMAXH={h}", f"-DINTER={inter}", f"-DSCALE2={sc}", "-c", f"{HERE}/vfcodec.c", "-o", o + ".o"], check=True)
    lld = (glob.glob(os.path.expanduser("~/.rustup/toolchains/*/lib/rustlib/*/bin/rust-lld")) + ["ld.lld"])[0]
    subprocess.run([lld] + (["-flavor", "gnu"] if "rust" in lld else []) +
                   ["-Ttext=0x10000", "-Tbss=0x20000000", "-e", "w_frame", o + ".o", "-o", o + ".elf"], check=True)
    return o + ".elf"


def emulate(job):
    """One key-frame-to-key-frame segment -> cycles per frame, stack bytes."""
    import unicorn as U, unicorn.arm_const as A, capstone as C
    from elftools.elf.elffile import ELFFile
    elf, streams, want = job
    f = ELFFile(open(elf, "rb"))
    sym = {s.name: s["st_value"] for s in f.get_section_by_name(".symtab").iter_symbols()}
    mu = U.Uc(U.UC_ARCH_ARM, U.UC_MODE_THUMB | U.UC_MODE_MCLASS)
    mu.ctl_set_cpu_model(A.UC_CPU_ARM_CORTEX_M4)
    mu.mem_map(0, 0x80000)
    mu.mem_map(0x20000000, 0x80000)
    for s in f.iter_segments():
        if s["p_type"] == "PT_LOAD" and s["p_filesz"]:
            mu.mem_write(s["p_vaddr"], s.data())
    md = C.Cs(C.CS_ARCH_ARM, C.CS_MODE_THUMB | C.CS_MODE_MCLASS)
    INP, STACK, STOP = 0x20060000, 0x20050000, 0x7f000
    hits, prev = Counter(), [0, 0]
    taken = Counter()

    def block(mu, addr, size, _):
        hits[addr, size] += 1
        if prev[0] + prev[1] != addr:
            taken[prev[0], prev[1]] += 1
        prev[0], prev[1] = addr, size
    mu.hook_add(U.UC_HOOK_BLOCK, block)
    table = {}

    def static(a, n):
        if (a, n) not in table:
            ins = list(md.disasm(bytes(mu.mem_read(a, n)), a))
            assert sum(i.size for i in ins) == n, "undecoded instruction"
            c = [cost(i) for i in ins]
            table[a, n] = (sum(x[0] for x in c), c[-1][1], len(ins))
        return table[a, n]

    def call(fn, *args):
        hits.clear(); taken.clear(); prev[:] = [0, 0]
        for r, v in zip((A.UC_ARM_REG_R0, A.UC_ARM_REG_R1), args):
            mu.reg_write(r, v)
        mu.reg_write(A.UC_ARM_REG_SP, STACK)
        mu.reg_write(A.UC_ARM_REG_LR, STOP | 1)
        mu.emu_start(sym[fn] | 1, STOP)
        cyc = sum(static(*k)[0] * n for k, n in hits.items()) + sum(static(*k)[1] * n for k, n in taken.items() if k[1])
        return cyc, sum(static(*k)[2] * n for k, n in hits.items())
    mu.mem_write(STACK - 8192, b"\xa5" * 8192)
    call("w_init")
    out = []
    for s in streams:
        mu.mem_write(INP, s + bytes(8))
        out.append(call("w_frame", INP, len(s)))
    stk = bytes(mu.mem_read(STACK - 8192, 8192))
    ram = f.get_section_by_name(".bss")["sh_size"]
    call("w_buf")
    assert bytes(mu.mem_read(mu.reg_read(A.UC_ARM_REG_R0), len(want))) == want, "emulated picture differs"
    return out, len(stk.lstrip(b"\xa5")), ram


def main():
    global REF, TMP
    ap = argparse.ArgumentParser()
    ap.add_argument("clip"); ap.add_argument("-o", "--out", default=os.path.join(HERE, "out"))
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    cv2.setNumThreads(1)
    frames, fps = vt.load(a.clip)
    frames = frames[[int(k * fps / FPS) for k in range(int(len(frames) / fps * FPS))]]
    REF = np.stack([cv2.resize(f, (135, 240), interpolation=cv2.INTER_AREA) for f in frames]).astype(float)
    for s, (w, h, cw, _) in SIZES.items():
        SRC[s] = np.stack([fit(f, w, h, cw) for f in frames])
    with tempfile.TemporaryDirectory() as TMP_:
        TMP = TMP_
        subprocess.run(["gcc", "-O3", "-march=native", "-w", "-DENCODER", "-shared", "-fPIC", f"{HERE}/vfcodec.c", "-o", f"{TMP}/libvf.so", "-lm"], check=True)
        jobs = [("inter", "136x240", q) for q in (110, 48, 20)]
        jobs += [("inter", s, q) for s in ("96x160", "72x120") for q in (110, 72, 48, 32, 20, 12)]
        jobs += [("intra", s, q) for s in SIZES for q in (110, 72, 48, 32, 20, 12)]
        jobs += [("x264", s, c) for s in SIZES for c in (18, 24, 30, 36, 42)]
        jobs += [("jpeg", s, q) for s in SIZES for q in (5, 10, 20, 30, 50, 70, 85)] + [("raw16", s, 0) for s in SIZES]
        cfg = [("96x160", 1), ("136x240", 0), ("72x120", 1), ("72x120", 0)]
        elfs = {c: build(*c) for c in cfg}
        with ProcessPoolExecutor(max(1, os.cpu_count() - 2)) as pool:      # raises if a worker dies
            keys = [(s, i, q) for s, i in cfg for q in (20, 48)]
            segs = [pool.submit(segments, k) for k in keys]
            rows = [pool.submit(rd, x) for x in jobs]
            ej, tag = [], []
            for k, f in zip(keys, segs):
                for seg, want in f.result():
                    ej.append((elfs[k[:2]], seg, want)); tag.append(k)
            res = list(pool.map(emulate, ej))
            rows = [f.result() for f in rows]
    emu = {}
    for t, j, (o, stack, ram) in zip(tag, ej, res):
        r = emu.setdefault(t, dict(cyc=[], ins=[], by=[], stack=0, ram=ram))
        r["cyc"] += [c for c, _ in o]; r["ins"] += [n for _, n in o]; r["by"] += [len(x) for x in j[1]]; r["stack"] = max(r["stack"], stack)
    print("kind size q | mean p95 max bytes | PSNR own-size, on-screen")
    for r in rows: print(r["kind"], r["size"], r["q"], "|", r["mean"], r["p95"], r["max"], "|", r["psnr"], r["screen_psnr"])
    print("\nEmulated Cortex-M4: size inter q | bytes | Mcycles mean/max | instr M | ms mean/max @64MHz | RAM bss, stack")
    er = []
    for (s, i, q), r in emu.items():
        c = np.array(r["cyc"]); slope, icpt = np.polyfit(r["by"], c, 1)
        d = dict(size=s, inter=i, q=q, bytes=round(np.mean(r["by"])), mcyc=round(c.mean() / 1e6, 2), mcyc_max=round(c.max() / 1e6, 2), minstr=round(np.mean(r["ins"]) / 1e6, 2),
                 ms=round(c.mean() / MHZ / 1e3, 1), ms_max=round(c.max() / MHZ / 1e3, 1), ram=r["ram"], stack=r["stack"], cyc_per_byte=round(slope), cyc_base=round(icpt))
        er.append(d); print(*d.values())
    json.dump(dict(rate_quality=rows, emulated=er), open(f"{a.out}/cpu_results.json", "w"), indent=1)


if __name__ == "__main__":
    main()
