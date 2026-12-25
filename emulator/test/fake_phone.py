#!/usr/bin/env python3
"""fake_phone.py CODED [--loss PERCENT] [--rate KB/s] [--taps N] [--shots PREFIX]

Plays the phone for the emulated watch without Bluetooth: opens the viewfinder, sends coded pictures by the rules in
ViewfinderService.h, and taps the shutter button. CODED comes from phone/test (EncoderTest). Without loss, every picture has to
arrive exactly and every tap has to be counted."""
import argparse, json, os, random, re, socket, struct, subprocess, sys, tempfile, time
HERE = os.path.dirname(os.path.abspath(__file__)); RING, W, H = 6144, 176, 240
a = argparse.ArgumentParser(); a.add_argument("coded"); a.add_argument("--loss", type=float, default=0); a.add_argument("--rate", type=float, default=44.4)
a.add_argument("--taps", type=int, default=12); a.add_argument("--shots"); a = a.parse_args(); random.seed(1)

d = open(a.coded, "rb").read(); frames = []; at = 0
while at < len(d):
    n = struct.unpack(">I", d[at:at + 4])[0]; frames.append(d[at + 4:at + 4 + n]); at += 4 + n + W * H

# what the user does: swipe up, open the app, tap the button (short and long, also beside it), then tap where nothing should happen
script = ["2000 down 120 200", "2050 move 120 150", "2100 move 120 90", "2150 up 120 90", "3300 down 40 50", "3360 up 40 50"]; t = 6000
for i in range(a.taps):
    x, y, hold = random.randint(180, 238), random.randint(65, 175), random.randint(20, 200)
    script += [f"{t} down {x} {y}", f"{t + hold} up {x} {y}"]
    if a.shots and i == 0: script += [f"{t + 260} shot pressed"]
    t += random.randint(600, 900)
for x, y in ((100, 120), (225, 20)): script += [f"{t} down {x} {y}", f"{t + 60} up {x} {y}"]; t += 700
script += [f"{t + 1000} quit"]
f = tempfile.NamedTemporaryFile("w", suffix=".txt"); f.write("\n".join(script) + "\n"); f.flush()

phone, watch = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
p = subprocess.Popen([HERE + "/../vfemu", "-w", "-L", str(watch.fileno()), "-f", HERE + "/../../viewfinder/out/viewfinder-emu.elf"] + (["-p", a.shots] if a.shots else []),
                     pass_fds=[watch.fileno()], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, env=dict(os.environ, SDL_VIDEODRIVER="dummy", VFEMU_INPUT=f.name), text=True)
watch.close(); phone.setblocking(False)
consumed = dropped = shutter = end = seq = i = 0; known = False; key = True; free = last = time.time()


def listen():
    """Takes in the watch's status messages; false once the watch has gone"""
    global consumed, dropped, shutter, end, key, known
    try:
        while True:
            m = phone.recv(64)
            if not m: return False
            consumed, _, n, shutter = struct.unpack("<IHHI", m)
            if not known: known = True; end = consumed
            if n != dropped: dropped = n; key = True
    except BlockingIOError: return True
    except OSError: return False


while p.poll() is None and listen():
    late = time.time() - last > .5
    if key or late: i = (i + 7) // 8 * 8                       # every 8th picture is a key picture
    pic = frames[i % len(frames)]
    if not known or not (end - consumed + len(pic) + 2 <= RING or late): time.sleep(.001); continue
    key = False; i += 1; start = end; end += len(pic) + 2; off = 0
    while off < len(pic) and listen():
        h = struct.pack("<BBHI", seq & 255, 1, len(pic), start) if off == 0 else struct.pack("<BBH", seq & 255, 0, off)
        n = min(len(pic) - off, 244 - len(h)); seq += 1
        if random.random() >= a.loss / 100:
            try: phone.send(h + pic[off:off + n])
            except OSError: break
        off += n; free = max(free, time.time()) + (n + len(h)) / a.rate / 1000; time.sleep(max(0, free - time.time()))
    last = time.time()
out = p.stdout.read(); code = p.wait(); m = re.search(r"RESULT (\{.*\})", out)
if not m: sys.exit("no result from the emulator: " + out[-300:])
r = json.loads(m[1])
print(f"loss {a.loss:g}%, {a.rate:g} KB/s: {r['fps']} pictures/s, {r['exact']} exact, {r['wrong']} wrong, taps counted {shutter} of {a.taps}")
sys.exit(code or not (r["exact"] and (a.loss or (r["wrong"] == 0 and shutter == a.taps))))
