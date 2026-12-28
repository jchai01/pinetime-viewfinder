#!/usr/bin/python3
"""demo.py: the emulated watch with a real phone. This PC's Bluetooth takes the place of the watch's radio.

Open the viewfinder on the emulated watch (swipe up, eye icon), then press Start in the phone app.
Needs BlueZ, python3-dbus and python3-gi (Ubuntu's own python has them), and emulator/build.sh and viewfinder/build.sh run."""
import os, signal, socket, struct, subprocess, sys
import dbus, dbus.service, dbus.mainloop.glib
from gi.repository import GLib

UUID = "7a1e00%02x-5b1d-4c6e-9f00-70696e657631"
SERVICE, DATA, STATUS = (UUID % i for i in (0x11, 0x12, 0x13))         # as in the watch's ViewfinderService.cpp
PROPS, MANAGER, G = "org.freedesktop.DBus.Properties", "org.freedesktop.DBus.ObjectManager", "org.bluez.Gatt"
HERE = os.path.dirname(os.path.abspath(__file__))
FIRMWARE = os.path.join(HERE, "../viewfinder/out/viewfinder-emu.elf")
status = bytes(12)
watch, theirs = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)


class Obj(dbus.service.Object):
    def __init__(self, bus, path, iface, props):
        self.path, self.iface, self.props = path, iface, props
        super().__init__(bus, path)

    @dbus.service.method(PROPS, in_signature="s", out_signature="a{sv}")
    def GetAll(self, i): return self.props

    @dbus.service.method(PROPS, in_signature="ss", out_signature="v")
    def Get(self, i, p): return self.props[p]


class Advert(Obj):
    @dbus.service.method("org.bluez.LEAdvertisement1")
    def Release(self): pass


class App(dbus.service.Object):
    objs = []

    @dbus.service.method(MANAGER, out_signature="a{oa{sa{sv}}}")
    def GetManagedObjects(self): return {dbus.ObjectPath(o.path): {o.iface: o.props} for o in self.objs}


class Data(Obj):
    count = 0

    @dbus.service.method(G + "Characteristic1", in_signature="a{sv}", out_signature="hq")
    def AcquireWrite(self, options):
        ours, other = socket.socketpair(socket.AF_UNIX, socket.SOCK_SEQPACKET)
        ours.setblocking(False)
        print("phone connected, packets up to", int(options.get("mtu", 23)) - 3, "bytes", flush=True)

        def ready(fd, condition):
            while True:
                try:
                    d = ours.recv(600)
                except BlockingIOError:
                    return True
                except OSError:
                    d = b""
                if not d:
                    print("phone disconnected", flush=True); ours.close(); return False
                Data.count += 1
                try:
                    watch.send(d, socket.MSG_DONTWAIT)
                except BlockingIOError:                 # the watch sees a gap in the packet numbers and recovers
                    print("the emulator is too slow, packet lost", flush=True)
                except OSError:
                    return False
        GLib.io_add_watch(ours.fileno(), GLib.IO_IN | GLib.IO_HUP, ready)
        fd = dbus.types.UnixFd(other)
        other.close()
        return fd, dbus.UInt16(options.get("mtu", 23))


class Status(Obj):
    on = False

    @dbus.service.method(G + "Characteristic1", in_signature="a{sv}", out_signature="ay")
    def ReadValue(self, options): return dbus.ByteArray(status)

    @dbus.service.method(G + "Characteristic1")
    def StartNotify(self): self.on = True

    @dbus.service.method(G + "Characteristic1")
    def StopNotify(self): self.on = False

    @dbus.service.signal(PROPS, signature="sa{sv}as")
    def PropertiesChanged(self, interface, changed, invalidated): pass


def main():
    global status
    dbus.mainloop.glib.DBusGMainLoop(set_as_default=True)
    bus, loop = dbus.SystemBus(), GLib.MainLoop()
    try:
        adapter = bus.get_object("org.bluez", "/org/bluez/hci0")
        powered = dbus.Interface(adapter, PROPS).Get("org.bluez.Adapter1", "Powered")
    except dbus.exceptions.DBusException as e:
        sys.exit("No Bluetooth on this PC. Try:  sudo systemctl start bluetooth; rfkill unblock bluetooth\n(%s)" % e.get_dbus_message())
    if not powered:
        sys.exit("This PC's Bluetooth is off. Turn it on in the settings, or run:  bluetoothctl power on")
    app = App(bus, "/viewfinder")
    service = Obj(bus, "/viewfinder/s", G + "Service1", {"UUID": SERVICE, "Primary": True})
    path = dbus.ObjectPath(service.path)
    data = Data(bus, "/viewfinder/s/data", G + "Characteristic1", {"UUID": DATA, "Service": path, "Flags": dbus.Array(["write-without-response"], "s"), "WriteAcquired": False})
    stat = Status(bus, "/viewfinder/s/status", G + "Characteristic1", {"UUID": STATUS, "Service": path, "Flags": dbus.Array(["read", "notify"], "s")})
    App.objs = [service, data, stat]
    advert = Advert(bus, "/viewfinder/advert", "org.bluez.LEAdvertisement1", {"Type": "peripheral", "ServiceUUIDs": dbus.Array([SERVICE], "s")})

    emu = subprocess.Popen([os.path.join(HERE, "vfemu"), "-w", "-L", str(theirs.fileno()), "-f", FIRMWARE] + sys.argv[1:], pass_fds=[theirs.fileno()])
    theirs.close()

    def from_watch(fd, condition):
        global status
        try:
            d = watch.recv(64)
        except OSError:
            d = b""
        if len(d) != 12:
            loop.quit(); return False
        if d[8:] != status[8:]: print("shutter tapped", flush=True)
        status = d
        if stat.on: stat.PropertiesChanged(G + "Characteristic1", {"Value": dbus.ByteArray(d)}, [])
        return True
    GLib.io_add_watch(watch.fileno(), GLib.IO_IN | GLib.IO_HUP, from_watch)

    def fail(e): print("Bluetooth error:", e, flush=True); loop.quit()
    dbus.Interface(adapter, G + "Manager1").RegisterApplication(app, {}, reply_handler=lambda: None, error_handler=fail)
    dbus.Interface(adapter, "org.bluez.LEAdvertisingManager1").RegisterAdvertisement(advert, {}, reply_handler=lambda: print("waiting for the phone", flush=True), error_handler=fail)
    for s in (signal.SIGINT, signal.SIGTERM): GLib.unix_signal_add(GLib.PRIORITY_DEFAULT, s, loop.quit)
    try:
        loop.run()                                     # BlueZ removes the service and the advert when this process ends
    finally:
        watch.close()
        try: emu.wait(3)
        except subprocess.TimeoutExpired: emu.terminate()
    print("packets received:", Data.count)


main()
