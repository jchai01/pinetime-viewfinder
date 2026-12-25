#!/bin/bash
# Builds both speed-test images into firmware/out: "fast" (long packets + 2M PHY) and "stock" radio settings.
# Tools live in firmware/tools; Python packages in firmware/tools/venv.
set -e
cd "$(dirname "$0")"; T=$PWD/tools
export PATH="$T/venv/bin:$T/node/node_modules/.bin:$PATH"
build() {
  cmake -G "Unix Makefiles" -S InfiniTime -B build-$1 -DCMAKE_BUILD_TYPE=Release -DBLE_FAST=$2 -DBUILD_DFU=1 \
    -DARM_NONE_EABI_TOOLCHAIN_PATH=$T/gcc-arm-none-eabi-10.3-2021.10 -DNRF5_SDK_PATH=$T/nRF5_SDK_15.3.0_59ac345 > build-$1.log 2>&1 &&
  nice cmake --build build-$1 --target pinetime-mcuboot-app -- -j6 >> build-$1.log 2>&1 || { echo "$1 FAILED, see build-$1.log"; return 1; }
  mkdir -p out
  cp build-$1/src/pinetime-mcuboot-app-dfu-*.zip out/speedtest-$1-dfu.zip
  cp build-$1/src/pinetime-mcuboot-app-image-*.bin out/speedtest-$1.bin
  echo "$1 ok"; grep -A3 "Memory region" build-$1.log | tail -4
}
build fast ON & a=$!; build stock OFF & b=$!
wait $a; wait $b; ls -l out
