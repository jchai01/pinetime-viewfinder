#!/bin/bash
# build.sh [watch|emulator]...   Builds the viewfinder firmware. Uses the tools in ../firmware/tools.
#   watch     out/viewfinder-dfu.zip and out/viewfinder.bin for a real PineTime
#   emulator  out/viewfinder-emu.elf, the same code with packets taken from the emulator instead of the radio
set -e
cd "$(dirname "$0")"; T=$(cd ../firmware/tools && pwd); mkdir -p out
export PATH="$T/venv/bin:$T/node/node_modules/.bin:$PATH"
build() { # name, target, extra cmake options
  local n=$1 t=$2; shift 2
  cmake -G "Unix Makefiles" -S InfiniTime -B build-$n -DCMAKE_BUILD_TYPE=Release -DBLE_FAST=ON "$@" \
    -DARM_NONE_EABI_TOOLCHAIN_PATH=$T/gcc-arm-none-eabi-10.3-2021.10 -DNRF5_SDK_PATH=$T/nRF5_SDK_15.3.0_59ac345 > build-$n.log 2>&1 &&
  nice cmake --build build-$n --target $t -- -j6 >> build-$n.log 2>&1 || { grep -m5 "error:" build-$n.log; echo "$n FAILED, see build-$n.log"; return 1; }
  echo "$n ok"; grep -A3 "Memory region" build-$n.log | tail -4
}
pids=()
for x in ${@:-watch emulator}; do case $x in
  watch) (build watch pinetime-mcuboot-app -DBUILD_DFU=1 && cp build-watch/src/pinetime-mcuboot-app-dfu-*.zip out/viewfinder-dfu.zip &&
          cp build-watch/src/pinetime-mcuboot-app-image-*.bin out/viewfinder.bin) & pids+=($!);;
  emulator) (build emulator pinetime-app -DVF_EMU_INJECT=ON && cp build-emulator/src/pinetime-app-1*.out out/viewfinder-emu.elf) & pids+=($!);;
esac; done
for p in "${pids[@]}"; do wait $p; done
