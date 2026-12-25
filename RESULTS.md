# Results: PineTime as a camera viewfinder

The videos and stills named here show people and are not included; the scripts make them from your own clip.

> **Update, 2026-12-23:** the complete watch firmware now runs in an emulator, see `README.md`. It corrects two numbers below.
> Decoding a 136x240 frame takes about 80 ms, not 56: the 56 ms left out flash wait states. The whole watch manages about
> 9 pictures/s at q72, below the 14.5 the screen allows. InfiniTime also leaves the processor's flash cache off;
> without the cache it is 6 pictures/s, so the viewfinder firmware switches it on.

Clip: 24.8 s, handheld, Pixel 6a rear camera, 1080x1920 portrait, 740 frames, dark venue
with flashing screens and one fast pan. One clip only.

## Recommendation: try the PineTime, conditionally
- **Pass mark, speed: met on paper.** 120x120, 16 greys, uncompressed: 6.9 fps at 50 KB/s.
- **Pass mark, readability: likely met in greyscale, needs your eye.** Judged from stills reduced to 88 px;
  confirm with `results/watchsize.mp4`. Black-and-white and edges-only are not readable enough.
- **Condition:** stock InfiniTime probably cannot reach 50 KB/s (see Bluetooth). Measure this first.
  If a modified firmware cannot sustain about 25 KB/s, go to the Waveshare ESP32-S3.

## What to send (simple encodings only; superseded by the codec section below)
**Whole frame, 72x120, 16 greys, no dithering, uncompressed: 4328 bytes, 11.6 fps at 50 KB/s, 6.9 fps at 30 KB/s.**
- The square crop drops 44% of a portrait frame, so it cannot show whether head or feet are cut off in the
  recorded shot. The whole-frame view can.
- Run-length and changed-block coding save only 1-10% (mean) on handheld greyscale. Nearly every block changes.
  With one key frame per second at 5 fps, 1 frame in 5 is a key frame, so the 95th percentile is mostly
  key-frame size anyway.
- Of the encodings in the original plan, JPEG is the only one that pays: q50 is 1,954 bytes at p95 for the same view (25.6 fps at 50 KB/s).
  Decode time on the watch is unknown. Keep it as the fallback for a slow link.
- Dithering 16 greys adds visible texture and no useful detail.

## Better compression, and what the CPU can take
CPU: nRF52832, Cortex-M4F at 64 MHz, 64 KB RAM, 512 KB flash, no video hardware.
`cpu_test/vfcodec.c` is a small video codec written for it (8x8 DCT, prediction, adaptive range coder,
optional motion compensation). Tested at 10 fps with a key frame every second.

| Stream (whole frame) | Mean B | p95 B | PSNR on 240-line screen | fps at 30 KB/s (p95) | Decode, 100% CPU | RAM |
|---|--:|--:|--:|--:|--:|--:|
| 72x120 raw, 16 greys | 4328 | 4328 | 24.4 dB | 6.9 | not emulated | 1-2 KB est. |
| 72x120 codec with motion, q32 | 1093 | 1890 | 24.5 dB | 15.9 | about 22 ms | 12.4 KB |
| **136x240 codec, no motion, q72** | **2515** | **3016** | **30.6 dB** | **9.9** | **about 56 ms** | **4.1 KB** |

- At matched quality (about 34.7 dB at 72x120) the motion codec needs 1.1 KB, JPEG about 2.5 KB, raw 4.3 KB.
  H.264 (x264 veryslow) needs about 0.9 KB, so little further gain is available.
- Full screen resolution beats 72x120 at any quality, in fewer bytes than raw 72x120.
- Motion compensation at 136x240 would need about 36 KB of RAM. It does not fit.
- Decode costs roughly 800-1000 cycles per compressed byte plus a fixed part. With half the CPU free, the
  136x240 stream decodes at about 9 fps and the 72x120 one at about 22 fps. The screen allows about 14.5 fps.
- Cycle counts come from running the compiled Arm code in an emulator with Cortex-M4 instruction timings, on
  four 1-second segments per setting, including the largest frame. They assume no flash wait states and exclude
  Bluetooth and operating-system load. "Half the CPU" is an assumption. The two decode times above are
  interpolated or extrapolated from the emulated settings (q20 and q48). RAM includes stack, not input buffers.
- See `results/codec_preview.mp4` (30 KB/s, half the CPU) and `results/cpu_results.json`.

## Bluetooth (from InfiniTime source 840348c; ceilings calculated, not measured)
The bundled NimBLE settings have data length extension and 2M PHY both set to 0, and I found no override.

| Link setup | Theoretical ceiling |
|---|--:|
| 1M PHY, 27-byte link packets (stock settings) | about 39 KB/s |
| 1M PHY, 251-byte packets | about 99 KB/s |
| 2M PHY, 251-byte packets | about 175 KB/s |

Real throughput will be lower. So 50 KB/s needs a firmware change, and 170 KB/s is close to a best case.

## Bluetooth measured: Pixel 6a to this laptop (not a PineTime)
Pixel 6a (Android 16) sending 244-byte numbered packets to the laptop (Linux 6.8, Intel adapter),
RSSI about -30 dBm, high connection priority. One session, 2026-12-22.

| Mode | Length | Average KB/s | Slowest second | Lost |
|---|--:|--:|--:|--:|
| 2M PHY, L2CAP channel | 62 s | **44.4** | **32.9** | 0 |
| 2M PHY, L2CAP channel | 13-16 s, 3 runs | 71.1, 76.6, 77.9 | 57.6 | 0 |
| 2M PHY, GATT write without response | 12-16 s, 3 runs | 54.7, 63.5, 65.6 | 29.3 | 0-3 packets |
| 1M PHY, L2CAP channel | 14 s | 37.6 | 29.0 | 0 |

- Speed varied widely with no change of settings; an early GATT trial managed only 18 KB/s. Cause not found.
- At the long run's 44 KB/s, 136x240 (p95 3,016 B) gives 14.7 fps, and 10.9 fps in its slowest second.
- When sending flat out, data queued in the phone for 1-3 s. A real app must pace itself and drop old frames.
- GATT runs showed 0-3 missing packets and some repeats. The repeats were seen at the start of a run, which
  suggests the laptop's Bluetooth service rather than radio loss. Not confirmed.
- Every run used long radio packets. Stock InfiniTime's 27-byte packets could not be reproduced. Scaling the 1M result
  by the calculated ceilings (39/99) suggests roughly 15 KB/s for stock: about 5 fps at 136x240, 8 fps for
  the 72x120 motion codec. This is a rough estimate.
- Data: `results/ble_60s.json`, `ble_modes.json`, `ble_alternating.json`. Rerun: `ble_test/run.sh` (see its header).

## Screen draw limit (8 MHz SPI, calculated)
| Drawn area | 16-bit | 12-bit |
|---|--:|--:|
| 120x120 native (about 1.15 cm wide) | 34.7 fps | 46.3 fps |
| 240x240 stretched | 8.7 fps | 11.6 fps |
| 144x240, whole frame stretched, bars not redrawn | 14.5 fps | 19.3 fps |

These assume drawing overlaps with receiving. If the watch receives and then draws, the times add up:
the square 120x120 view stretched at 16-bit falls to 3.9 fps at 50 KB/s (a fail); the whole-frame view gets 6.4 fps.

## RAM
From the released InfiniTime 1.16.1 image: 23.5 KB static, 1 KB main stack, **40.9 KB heap**. Task stacks in the
source take up to about 12.4 KB of that, leaving roughly 28 KB before screens, queues and Bluetooth
allocations. The 20 KB budget is plausible, but free heap was not measured on a running watch.

| Decoder | Estimated RAM | Fits 20 KB? |
|---|--:|---|
| Raw or run-length, drawn as it arrives | 1-2 KB | yes |
| Changed blocks with XOR (needs previous frame) | 5-9 KB | yes |
| JPEG (TJpgDec-style) plus input buffer | 5-7 KB | yes |

## Full table
Bytes include an 8-byte frame header and block maps. Fps = link speed / p95 bytes, capped at the camera's 29.9;
the screen limit is not applied. KB = 1000 bytes. Frames sampled at 5 fps. "fit" is the letterboxed version;
its black bars are not sent. JPEG is made from 8-bit grey only. `results.csv` also has a simulation
in which the newest frame is sent whenever the link is free.

| View | Variant | Encoding | Mean B | p95 B | Max B | 30 KB/s | 50 KB/s | 100 KB/s | 170 KB/s |
|---|---|---|--:|--:|--:|--:|--:|--:|--:|
| crop120 (120x120) | g16 | raw | 7208 | 7208 | 7208 | 4.2 | 6.9 | 13.9 | 23.6 |
| crop120 (120x120) | g16 | rle | 6493 | 6833 | 6868 | 4.4 | 7.3 | 14.6 | 24.9 |
| crop120 (120x120) | g16 | blocks | 6891 | 7204 | 7250 | 4.2 | 6.9 | 13.9 | 23.6 |
| crop120 (120x120) | g16dith | raw | 7208 | 7208 | 7208 | 4.2 | 6.9 | 13.9 | 23.6 |
| crop120 (120x120) | g16dith | rle | 6759 | 6992 | 7036 | 4.3 | 7.2 | 14.3 | 24.3 |
| crop120 (120x120) | g16dith | blocks | 7078 | 7256 | 7267 | 4.1 | 6.9 | 13.8 | 23.4 |
| crop120 (120x120) | bw | raw | 1808 | 1808 | 1808 | 16.6 | 27.7 | 29.9 | 29.9 |
| crop120 (120x120) | bw | rle | 1689 | 1746 | 1770 | 17.2 | 28.6 | 29.9 | 29.9 |
| crop120 (120x120) | bw | blocks | 1685 | 1847 | 1852 | 16.2 | 27.1 | 29.9 | 29.9 |
| crop120 (120x120) | edge | raw | 1808 | 1808 | 1808 | 16.6 | 27.7 | 29.9 | 29.9 |
| crop120 (120x120) | edge | rle | 1782 | 1821 | 1823 | 16.5 | 27.5 | 29.9 | 29.9 |
| crop120 (120x120) | edge | blocks | 1629 | 1748 | 1776 | 17.2 | 28.6 | 29.9 | 29.9 |
| crop80 (80x80) | g16 | raw | 3208 | 3208 | 3208 | 9.4 | 15.6 | 29.9 | 29.9 |
| crop80 (80x80) | g16 | rle | 3056 | 3161 | 3174 | 9.5 | 15.8 | 29.9 | 29.9 |
| crop80 (80x80) | g16 | blocks | 3137 | 3235 | 3242 | 9.3 | 15.5 | 29.9 | 29.9 |
| crop80 (80x80) | g16dith | raw | 3208 | 3208 | 3208 | 9.4 | 15.6 | 29.9 | 29.9 |
| crop80 (80x80) | g16dith | rle | 3117 | 3185 | 3192 | 9.4 | 15.7 | 29.9 | 29.9 |
| crop80 (80x80) | g16dith | blocks | 3182 | 3241 | 3245 | 9.3 | 15.4 | 29.9 | 29.9 |
| crop80 (80x80) | bw | raw | 808 | 808 | 808 | 29.9 | 29.9 | 29.9 | 29.9 |
| crop80 (80x80) | bw | rle | 780 | 799 | 805 | 29.9 | 29.9 | 29.9 | 29.9 |
| crop80 (80x80) | bw | blocks | 755 | 827 | 828 | 29.9 | 29.9 | 29.9 | 29.9 |
| crop80 (80x80) | edge | raw | 808 | 808 | 808 | 29.9 | 29.9 | 29.9 | 29.9 |
| crop80 (80x80) | edge | rle | 808 | 815 | 815 | 29.9 | 29.9 | 29.9 | 29.9 |
| crop80 (80x80) | edge | blocks | 769 | 807 | 814 | 29.9 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | g16 | raw | 4328 | 4328 | 4328 | 6.9 | 11.6 | 23.1 | 29.9 |
| fit120 (72x120) | g16 | rle | 4010 | 4150 | 4206 | 7.2 | 12.0 | 24.1 | 29.9 |
| fit120 (72x120) | g16 | blocks | 4118 | 4307 | 4357 | 7.0 | 11.6 | 23.2 | 29.9 |
| fit120 (72x120) | g16dith | raw | 4328 | 4328 | 4328 | 6.9 | 11.6 | 23.1 | 29.9 |
| fit120 (72x120) | g16dith | rle | 4150 | 4234 | 4266 | 7.1 | 11.8 | 23.6 | 29.9 |
| fit120 (72x120) | g16dith | blocks | 4228 | 4346 | 4367 | 6.9 | 11.5 | 23.0 | 29.9 |
| fit120 (72x120) | bw | raw | 1088 | 1088 | 1088 | 27.6 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | bw | rle | 1021 | 1065 | 1070 | 28.2 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | bw | blocks | 968 | 1111 | 1113 | 27.0 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | edge | raw | 1088 | 1088 | 1088 | 27.6 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | edge | rle | 1087 | 1096 | 1097 | 27.4 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | edge | blocks | 1009 | 1073 | 1097 | 28.0 | 29.9 | 29.9 | 29.9 |
| fit80 (48x80) | g16 | raw | 1928 | 1928 | 1928 | 15.6 | 25.9 | 29.9 | 29.9 |
| fit80 (48x80) | g16 | rle | 1858 | 1907 | 1920 | 15.7 | 26.2 | 29.9 | 29.9 |
| fit80 (48x80) | g16 | blocks | 1869 | 1938 | 1949 | 15.5 | 25.8 | 29.9 | 29.9 |
| fit80 (48x80) | g16dith | raw | 1928 | 1928 | 1928 | 15.6 | 25.9 | 29.9 | 29.9 |
| fit80 (48x80) | g16dith | rle | 1896 | 1923 | 1928 | 15.6 | 26.0 | 29.9 | 29.9 |
| fit80 (48x80) | g16dith | blocks | 1896 | 1945 | 1949 | 15.4 | 25.7 | 29.9 | 29.9 |
| fit80 (48x80) | bw | raw | 488 | 488 | 488 | 29.9 | 29.9 | 29.9 | 29.9 |
| fit80 (48x80) | bw | rle | 471 | 488 | 489 | 29.9 | 29.9 | 29.9 | 29.9 |
| fit80 (48x80) | bw | blocks | 437 | 500 | 500 | 29.9 | 29.9 | 29.9 | 29.9 |
| fit80 (48x80) | edge | raw | 488 | 488 | 488 | 29.9 | 29.9 | 29.9 | 29.9 |
| fit80 (48x80) | edge | rle | 491 | 492 | 492 | 29.9 | 29.9 | 29.9 | 29.9 |
| fit80 (48x80) | edge | blocks | 470 | 494 | 497 | 29.9 | 29.9 | 29.9 | 29.9 |
| crop120 (120x120) | g16 | jpeg30 | 1923 | 2092 | 2144 | 14.3 | 23.9 | 29.9 | 29.9 |
| crop120 (120x120) | g16 | jpeg50 | 2499 | 2732 | 2823 | 11.0 | 18.3 | 29.9 | 29.9 |
| crop80 (80x80) | g16 | jpeg30 | 1125 | 1198 | 1219 | 25.0 | 29.9 | 29.9 | 29.9 |
| crop80 (80x80) | g16 | jpeg50 | 1412 | 1512 | 1541 | 19.8 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | g16 | jpeg30 | 1418 | 1538 | 1561 | 19.5 | 29.9 | 29.9 | 29.9 |
| fit120 (72x120) | g16 | jpeg50 | 1804 | 1954 | 1994 | 15.4 | 25.6 | 29.9 | 29.9 |
| fit80 (48x80) | g16 | jpeg30 | 875 | 934 | 957 | 29.9 | 29.9 | 29.9 | 29.9 |
| fit80 (48x80) | g16 | jpeg50 | 1069 | 1153 | 1173 | 26.0 | 29.9 | 29.9 | 29.9 |

## Not measured
Bluetooth throughput and packet loss on a PineTime, decode time on the watch, and end-to-end delay. The preview includes
transfer time at an assumed 50 KB/s but not those, nor the screen limit. Link speeds are estimates.

## Rerun
`python3 viewfinder_test.py CLIP.mp4 -o results` (add `--preview-speed 30` to preview a slower link)

`python3 cpu_test/cpu_test.py CLIP.mp4 -o results`, `python3 cpu_test/codec_preview.py CLIP.mp4 results`
(also need gcc, clang, lld or rust-lld, and `pip install unicorn capstone pyelftools`)
