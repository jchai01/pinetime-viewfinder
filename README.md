# PineTime camera viewfinder

Shows your phone's camera on a PineTime and takes the photo from the watch, so you can frame yourself with the good rear camera.

**[Watch the demo video](https://youtube.com/shorts/mxs_hkfROPw)**

**Status: Proof of concept. Works on a real PineTime: one person has used it with a Pixel 9 Pro, with the live camera picture on the watch and photos taken from the watch. On that watch only the slowest connection mode stayed connected. If you have a PineTime, please try it.**

| Tested with | Pictures/s | Delay |
| ------------------------------------------------------------------------------- | ---------: | -----------: |
| **Real PineTime** with a Pixel 9 Pro (Android 17), one reading, slowest connection mode | 4.9 | 0.43 s |
| Pixel 6a mirroring its camera over Bluetooth to a PC running the emulated watch | 9-10 | about 0.23 s |
| Emulator only, detailed 24 s clip, 44 KB/s link | 7.7 | 0.16 s |
| Emulator only, same clip, 15 KB/s link | 4.8 | 0.23 s |

The emulator runs the real firmware (InfiniTime 1.16.1 plus this app) with the watch's processor speed, memory and display timing. It does not emulate the Bluetooth radio, and that is where the real watch differs: both faster modes lost the connection after about 6 seconds, while small packets held at 11 KB/s. **The open question is why, and whether other watches and phones do better.**

## Why

I saw an Apple Watch work as the viewfinder for an iPhone. 99% of what smartwatches do is useless to me, and this is possibly the one function I would actually use. Paying today's smartwatch prices for that alone makes no sense, so the question was: **what is the cheapest hardware I can get away with for this functionality?**

> [!WARNING]
> **Check the shipping before you buy a PineTime.** It can cost more than the watch, and some countries cannot order at all.
> Example quotes from the [Pine Store](https://pine64.com/product/pinetime-smartwatch-sealed/) as of 25 December 2026, for one $26.99 watch:
>
> | To | Shipping |
> |---|---|
> | Germany | $18 with VAT included, or $35 by courier plus import tax |
> | United Kingdom | $35 by courier plus import tax |
> | United States | $18 |
> | Singapore, mainland China, India | no shipping option offered |
>
> [Other](https://news.ycombinator.com/item?id=40785148) [buyers](https://news.ycombinator.com/item?id=36378868) have hit the same problem. Since the goal is to recommend the cheapest and most accessible option, this made me think twice, and it is why the project was built with an emulator instead of an actual watch.

## Test it on a real PineTime

You need Android 13 or later. This firmware has been tried on one watch so far, so only flash it if you are comfortable recovering your watch (PineTime Dev Kit + Raspberry Pi Debug Probe should work).

1. Download `viewfinder.apk` and `viewfinder-dfu.zip` from the newest [release](https://github.com/jchai01/pinetime-viewfinder/releases).
1. On the watch, allow updates in Settings > Over-the-air. Flash `viewfinder-dfu.zip` with Gadgetbridge or nRF Connect. **Do not validate it** (Settings > Firmware):
   until you do, a reset brings your old firmware back.
1. Disconnect the watch from Gadgetbridge and install `viewfinder.apk` on the phone. If you have a version from before 0.2.0, uninstall it first: the signing key has changed.
1. On the watch, swipe up and open the eye icon.
1. In the phone app, tap **Test without the camera**, then **Stop**. Next tap **Start** and share only the camera app.
   The connection may drop a few times at first: the app then tries slower modes by itself, which can take about half a minute.
1. To take photos from the watch, tap **Allow photos from the watch** once and switch the service on. Then tap the white button
   beside the picture.

**Please report:** phone model, the app version (shown at the top of the app), the status line in the app during the test (pictures/s, delay, KB/s, connection mode) and any lines under "Earlier:", whether the picture
froze or broke up, and whether the button took a photo. A failure is just as useful.

## Limitations

- **Mirrors the screen.** The phone app has no camera of its own. It shares the screen while your camera app runs, which keeps that app's full photo quality. The phone must stay unlocked with the camera open.
- **Slow to settle on a real watch.** The app starts with the fastest mode and steps down when the connection drops. It starts over each time the app is closed completely.
- **Asks for permission at every start.** Android requires this for screen sharing and it cannot be remembered.
- **The shutter button needs an accessibility service.** Android warns that it can view and control the screen. Here it only looks for the camera's shutter button, and only when you tap the watch.
- **Only tried with the Pixel Camera**, on a Pixel 6a (Android 16) and a Pixel 9 Pro (Android 17). The preview has to fill the width, in 3:4, 16:9 or 1:1, between black areas. Other camera apps may be cropped wrongly or have a shutter button it does not recognise.
- **Grey, 176x240, compressed.** Good for framing, not for checking focus or colour.
- **The Bluetooth stream is not encrypted.**
- **Little memory to spare:** about 5 KB is free while streaming. Battery use is unmeasured.
- Android only, and not part of Gadgetbridge.

## Future improvements

Ideas only, none of these are built yet.

- **Find out why the faster modes drop on a real watch.** The main suspect is larger radio packets (data length extension), which this firmware switches on and standard InfiniTime leaves off. The next step is a test firmware with them switched off; if the connection still drops, the 2M radio speed is the next suspect. The emulator cannot reproduce this, so it needs someone with a real PineTime.
- **Send bigger chunks without larger radio packets.** If the suspect is right, the radio can split the chunks itself, which should be faster than the 20-byte packets used now.
- **Remember the connection mode that worked** for each watch, to skip the drops at the start, with a button to try the faster modes again.

## Demo without a watch

This reproduces the [demo video](https://youtube.com/shorts/mxs_hkfROPw). Tested with Linux (Ubuntu 22) with Bluetooth and a phone with Android 13 or later. The watch firmware and phone app are included, so only the emulator has to be built.

**1. Get the project and build the emulator**

```
sudo apt install git gcc g++ cmake libpng-dev libsdl2-dev bluez python3-dbus python3-gi adb
git clone https://github.com/jchai01/pinetime-viewfinder.git
cd pinetime-viewfinder
emulator/build.sh
```

**2. Install the app on the phone**

```
adb install phone/app/viewfinder.apk
```

The cable is not needed after this. You can also copy the APK to the phone and open it there.

**3. Allow the watch to take photos**

Open **Watch viewfinder** on the phone, tap **Allow photos from the watch** and switch on **Watch viewfinder shutter**. If Android calls it a restricted setting, open the app's App info page, tap the three dots, choose **Allow restricted settings** and try again.

**4. Start the watch**

Turn on Bluetooth on the PC and the phone, but do not pair them. Then run:

```
emulator/demo.py
```

A PineTime window opens and the terminal prints `waiting for the phone`. The `Unknown ST7789 command` lines are harmless. In the window, click to tap and drag to swipe; the space bar is the side button. Swipe up from the clock and click the eye icon. The watch shows "Waiting for phone camera".

**5. Connect the phone**

In the phone app, tap **Start**, allow nearby devices if asked, choose to share one app and pick your camera. If Android asks which app to open, choose the camera again. The terminal prints `phone connected` and the camera picture appears on the watch.

**If it does not work**

- `No Bluetooth on this PC`: the Bluetooth service is stopped or the adapter is switched off. Run `sudo systemctl start bluetooth` and `rfkill unblock bluetooth`, wait a few seconds and try again.
- `No module named dbus`: another Python is being used. Run `/usr/bin/python3 emulator/demo.py`.
- The phone does not connect or keeps dropping: disconnect or unpair the phone and PC in their Bluetooth settings, then tap **Stop** and **Start**.
- To check the connection alone, tap **Test without the camera**, which sends a test picture.

## Build

Only needed if you want to change the code. For the demo, `emulator/build.sh` is enough. To build everything on Linux (x86-64):

```
./setup.sh              # fetches the compiler, Nordic SDK and InfiniTime, about 2 GB
viewfinder/build.sh     # watch and emulator firmware
emulator/build.sh       # fetches and builds the emulator (cmake, gcc, libpng, SDL2)
phone/build.sh          # phone app (Android SDK 34, build tools 35.0.0, a debug keystore; "release" uses the release key)
```

The automatic tests need no phone and only print results; they do not show the demo:

```
emulator/test/run.sh    # streaming, packet loss, shutter button (needs Java and numpy)
phone/test/run.sh       # preview finder, encoder (needs Java and numpy)
```

An app you build yourself has a different signature, so uninstall the ready-built one first.

## Where things are

| | |
| ---------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `viewfinder/viewfinder.patch` | the watch app, Bluetooth service and decoder, as changes to InfiniTime 1.16.1. After `setup.sh` they are in `viewfinder/InfiniTime/src`: `displayapp/screens/Viewfinder.cpp`, `components/ble/ViewfinderService.*` (the protocol is described there), `components/viewfinder/` |
| `phone/app/src/` | the Android app: `Capture` screen, `Preview` crop, `Encoder`, `Link` Bluetooth, `Shutter` button |
| `emulator/` | `vfemu.c` runs the firmware (options at the top), `demo.py` connects a real phone, `clip.py` converts a video for tests, `infiniemu.patch` adds display, flash and processor timing |
| `cpu_test/` | reference codec and decoding cost |
| `firmware/`, `ble_test/` | separate Bluetooth speed test, watch and phone side (`./setup.sh speedtest` first) |
| `viewfinder_test.py`, `RESULTS.md` | first study of picture formats |

## Credits

[InfiniTime](https://github.com/InfiniTimeOrg/InfiniTime) and [InfiniEmu](https://github.com/pipe01/InfiniEmu), both GPL-3.0; the patches here are under the same licence. The code was written with AI assistance (Claude).
