#!/usr/bin/python3
"""Laptop side: advertises a GATT service through BlueZ, logs every packet, prints a summary per run.
    /usr/bin/python3 receiver.py [--runs N] [--timeout S] [--json FILE]"""
import argparse, ctypes, json, os, socket, struct, threading, time
import dbus, dbus.service, dbus.mainloop.glib
from gi.repository import GLib
SVC, CHR = ("7a1e000%d-5b1d-4c6e-9f00-70696e657631" % i for i in (1, 2))
OM, PROP = "org.freedesktop.DBus.ObjectManager", "org.freedesktop.DBus.Properties"
G = "org.bluez.Gatt"
runs, a, loop = [], None, None


class Obj(dbus.service.Object):
    def __init__(self, bus, path, iface, props):
        self.path, self.iface, self.props = path, iface, props
        super().__init__(bus, path)

    @dbus.service.method(PROP, in_signature="s", out_signature="a{sv}")
    def GetAll(self, i): return self.props

    @dbus.service.method(PROP, in_signature="ss", out_signature="v")
    def Get(self, i, p): return self.props[p]


class Advert(Obj):
    @dbus.service.method("org.bluez.LEAdvertisement1")
    def Release(self): pass


class App(dbus.service.Object):
    objs = []

    @dbus.service.method(OM, out_signature="a{oa{sa{sv}}}")
    def GetManagedObjects(self):
        return {dbus.ObjectPath(o.path): {o.iface: o.props} for o in self.objs}


class Char(Obj):
    @dbus.service.method(G + "Characteristic1", in_signature="a{sv}", out_signature="hq")
    def AcquireWrite(self, opt):
        ours, theirs = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
        ours.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 1 << 20)
        ours.setblocking(False)
        mtu = int(opt.get("mtu", 23))
        print("phone connected, mtu", mtu, flush=True)
        log = []

        def ready(fd, cond):
            while True:
                try:
                    d = ours.recv(600)
                except BlockingIOError:
                    return True
                if not d:
                    ours.close(); return False
                log.append((time.monotonic(), len(d)) + struct.unpack(">II", d[:8]))

        def idle():                    # BlueZ keeps the channel open between runs
            if log and time.monotonic() - log[-1][0] > 3:
                finish(log[:]); log.clear()
            return ours.fileno() >= 0
        GLib.timeout_add(500, idle)
        GLib.io_add_watch(ours.fileno(), GLib.IO_IN | GLib.IO_HUP, ready)
        fd = dbus.types.UnixFd(theirs)
        theirs.close()
        return fd, dbus.UInt16(mtu)


PSMS = {0xC1: (512, 244), 0xC3: (16384, 244)}   # channel: (receive MTU, app packet size)


def l2cap(psm):
    """LE L2CAP channel. Linux 6.8 lets the sender have about MTU/247 packets in flight, so the
    512 channel is a small window (about 3, watch-like) and the 16384 one a large window."""
    mtu, size = PSMS[psm]
    s = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_SEQPACKET, socket.BTPROTO_L2CAP)
    addr = struct.pack("<HH6sHBx", socket.AF_BLUETOOTH, psm, bytes(6), 0, 1)     # LE public
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.bind(s.fileno(), addr, len(addr)):
        raise OSError(ctypes.get_errno(), "bind")
    s.setsockopt(274, 13, struct.pack("<H", mtu))                                 # BT_RCVMTU
    if libc.listen(s.fileno(), 1):
        raise OSError(ctypes.get_errno(), "listen")
    while True:
        fd = libc.accept(s.fileno(), None, None)
        if fd < 0:
            print("ERROR accept", ctypes.get_errno(), flush=True); return
        print("channel", hex(psm), "connected", flush=True)
        log, buf = [], b""
        while True:
            try:
                d = os.read(fd, 4096)
            except OSError:
                break
            if not d: break
            now, buf = time.monotonic(), buf + d
            while len(buf) >= size:
                log.append((now, size) + struct.unpack(">II", buf[:8])); buf = buf[size:]
        os.close(fd)
        GLib.idle_add(lambda: finish(log) and False)


def finish(log):
    if len(log) < 100:
        print("run too short:", len(log), "packets", flush=True); return
    t = [x[0] for x in log]
    dur, n = t[-1] - t[0], sum(x[1] for x in log)
    seqs = {x[2] for x in log}
    lost = max(seqs) + 1 - len(seqs)
    win = [0] * int(dur)                                     # whole one-second windows
    for x in log:
        k = int(x[0] - t[0])
        if k < len(win): win[k] += x[1]
    win = sorted(w / 1000 for w in win)
    gaps = sorted(b - c for b, c in zip(t[1:], t))
    # queueing delay relative to the best packet; clocks need not agree
    lag = sorted(x[0] - x[3] / 1000 for x in log)
    r = dict(packets=len(log), payload=log[0][1], seconds=round(dur, 1), KBps=round(n / dur / 1000, 1), lost=lost,
             order_ok=all(b[2] > c[2] for b, c in zip(log[1:], log)),
             sec_min=round(win[0], 1), sec_p5=round(win[len(win) // 20], 1), sec_max=round(win[-1], 1),
             longest_gap_ms=round(gaps[-1] * 1000), extra_delay_p95_ms=round((lag[int(len(lag) * .95)] - lag[0]) * 1000))
    runs.append(r)
    print("RESULT", json.dumps(r), flush=True)
    if a.json: json.dump(runs, open(a.json, "w"), indent=1)
    if len(runs) >= a.runs: GLib.timeout_add(500, loop.quit)


def main():
    global a, loop
    ap = argparse.ArgumentParser()
    ap.add_argument("--runs", type=int, default=1); ap.add_argument("--timeout", type=int, default=300); ap.add_argument("--json")
    a = ap.parse_args()
    dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
    bus, loop = dbus.SystemBus(), GLib.MainLoop()
    ad = bus.get_object("org.bluez", "/org/bluez/hci0")
    app = App(bus, "/bletest")
    s = Obj(bus, "/bletest/s", G + "Service1", {"UUID": SVC, "Primary": True})
    c = Char(bus, "/bletest/s/c", G + "Characteristic1", {"UUID": CHR, "Service": dbus.ObjectPath(s.path),
             "Flags": dbus.Array(["write-without-response"], "s"), "WriteAcquired": False})
    App.objs = [s, c]
    adv = Advert(bus, "/bletest/adv", "org.bluez.LEAdvertisement1", {"Type": "peripheral", "ServiceUUIDs": dbus.Array([SVC], "s")})

    def fail(e): print("ERROR", e, flush=True); loop.quit()
    dbus.Interface(ad, G + "Manager1").RegisterApplication(app, {}, reply_handler=lambda: None, error_handler=fail)
    dbus.Interface(ad, "org.bluez.LEAdvertisingManager1").RegisterAdvertisement(
        adv, {}, reply_handler=lambda: print("advertising", flush=True), error_handler=fail)
    for p in PSMS: threading.Thread(target=l2cap, args=(p,), daemon=True).start()
    GLib.timeout_add_seconds(a.timeout, loop.quit)
    loop.run()                                               # BlueZ drops both when this process exits


main()
