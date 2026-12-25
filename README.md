# PineTime camera viewfinder

Shows your phone's camera on a PineTime and takes the photo from the watch, so you can frame yourself with the good rear camera.

**[Watch the demo video](https://youtube.com/shorts/mxs_hkfROPw)**

**Status: Proof of concept. Works with a real phone and an emulated watch. Nobody has run it on a real PineTime yet. If you have one, please try it.**

| Tested with | Pictures/s | Delay |
| ------------------------------------------------------------------------------- | ---------: | -----------: |
| Pixel 6a mirroring its camera over Bluetooth to a PC running the emulated watch | 9-10 | about 0.23 s |
| Emulator only, detailed 24 s clip, 44 KB/s link | 7.7 | 0.16 s |
| Emulator only, same clip, 15 KB/s link | 4.8 | 0.23 s |

The emulator runs the real firmware (InfiniTime 1.16.1 plus this app) with the watch's processor speed, memory and display timing. It does not emulate the Bluetooth radio, so **the open question is how fast a real PineTime can receive.**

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

You need Android 13 or later. This is untested firmware, so only flash it if you are comfortable recovering your watch (PineTime Dev Kit + Raspberry Pi Debug Probe should work).

1. On the watch, allow updates in Settings > Over-the-air. Flash `viewfinder/out/viewfinder-dfu.zip` with Gadgetbridge or nRF Connect. **Do not validate it** (Settings > Firmware):
   until you do, a reset brings your old firmware back.
1. Disconnect the watch from Gadgetbridge and install `phone/app/viewfinder.apk`.
1. On the watch, swipe up and open the eye icon.
1. In the phone app, tap **Test without the camera**, then **Stop**. Next tap **Start** and share only the camera app.
1. To take photos from the watch, tap **Allow photos from the watch** once and switch the service on. Then tap the white button
   beside the picture.

**Please report:** phone model, the status line in the app during the test (pictures/s, delay, KB/s), whether the picture
froze or broke up, and whether the button took a photo. A failure is just as useful.

## Limitations

- **Mirrors the screen.** The phone app has no camera of its own. It shares the screen while your camera app runs, which keeps that app's full photo quality. The phone must stay unlocked with the camera open.
- **Asks for permission at every start.** Android requires this for screen sharing and it cannot be remembered.
- **The shutter button needs an accessibility service.** Android warns that it can view and control the screen. Here it only looks for the camera's shutter button, and only when you tap the watch.
- **Only tried with the Pixel Camera on a Pixel 6a** (Android 16). The preview has to fill the width, in 3:4, 16:9 or 1:1, between black areas. Other camera apps may be cropped wrongly or have a shutter button it does not recognise.
- **Grey, 176x240, compressed.** Good for framing, not for checking focus or colour.
- **The Bluetooth stream is not encrypted.**
- **Little memory to spare:** about 5 KB is free while streaming. Battery use is unmeasured.
- Android only, and not part of Gadgetbridge.

## Demo without a watch

On Linux with Bluetooth, SDL2, `python3-dbus` and `python3-gi`, after building the emulator and firmware (below):

```
emulator/demo.py
```

Click to tap, drag to swipe; the space bar is the side button. Then follow steps 3 to 5 above. Do not pair the phone with the PC.
If the connection keeps dropping, disconnect the phone's ordinary Bluetooth connection to the PC.

## Build

The firmware and phone app are included ready built; the emulator is not. To build on Linux (x86-64):

```
./setup.sh              # fetches the compiler, Nordic SDK and InfiniTime, about 2 GB
viewfinder/build.sh     # watch and emulator firmware
emulator/build.sh       # fetches and builds the emulator (cmake, gcc, libpng, SDL2)
phone/build.sh          # phone app (Android SDK 34, build tools 35.0.0, a debug keystore)

emulator/test/run.sh    # tests: streaming, packet loss, shutter button
phone/test/run.sh       # tests: preview finder, encoder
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

