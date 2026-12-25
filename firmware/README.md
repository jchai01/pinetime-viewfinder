# PineTime Bluetooth speed test firmware

InfiniTime 1.16.1 plus a "speed test" app and Bluetooth service that count incoming packets.
**Compiled, not yet run on a watch.** Only the counting code has been tested, on a PC (`test/run.sh`).

| File in `out/` | Radio settings |
|---|---|
| `speedtest-fast-dfu.zip` | long packets (251 bytes) and 2M PHY switched on |
| `speedtest-stock-dfu.zip` | same as normal InfiniTime |

`.zip` is for Bluetooth updates. `.bin` is for the debug probe, at offset 0x8000, leaving the bootloader alone.

## Run it
1. Charge the watch and note that it works with its original firmware first.
2. Allow updates on the watch (Settings > Over-the-air). Flash `fast` by Bluetooth (Gadgetbridge or nRF Connect) or with the probe:
   `openocd -f interface/cmsis-dap.cfg -c 'transport select swd' -f target/nrf52.cfg -c 'program out/speedtest-fast.bin verify 0x8000 reset exit'`
3. **Do not validate the firmware yet** (Settings > Firmware) if you flashed over Bluetooth. Until it is validated,
   a reset returns to the previous version. Validate only once Bluetooth works.
4. On the watch open the app with the stopwatch icon that comes first in the list. It shows live KB/s.
5. On the phone open "BLE speed test" and tap Start. Disconnect Gadgetbridge first, because a connected watch cannot be found.
   From the PC: `adb shell am start -n local.bletest/.Main --ei phy 2 --ei secs 60`, then `adb logcat -s BLETEST`.
   The line starting `WATCH` is the watch's own count and is the one to trust.
6. Check that line says `phy 2M, link packet 251`. If not, the fast settings did not take effect.
7. Repeat at least 3 times, also at arm's length, then flash `stock` and compare.

## What the result means
The viewfinder is already built. In the emulator it shows 7.7 pictures/s at 44 KB/s and 4.8 at 15 KB/s, so 15 KB/s or more is
enough. Below that, coarser pictures (`quality` in `phone/app/src/Link.java`) are the first thing to try.

This measures receiving only. The viewfinder itself also decodes and draws.

## Rebuild
`./build.sh` (about 20 s from clean). Changes to InfiniTime are in `speedtest.patch`. InfiniTime is GPLv3.
