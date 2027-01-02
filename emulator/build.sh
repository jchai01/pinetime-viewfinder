#!/bin/bash
# Fetches InfiniEmu (pinned), applies infiniemu.patch and builds vfemu. Needs cmake, gcc, libpng; SDL2 for the live window.
set -e
cd "$(dirname "$0")"
if [ ! -d InfiniEmu ]; then
  git clone https://github.com/pipe01/InfiniEmu.git
  git -C InfiniEmu checkout -q 3d9eba873ac9ea986bf60fbf07c5ef73b12de886
  # some submodules have SSH addresses, which need a GitHub account; fetch them over HTTPS
  git -C InfiniEmu -c url."https://github.com/".insteadOf="git@github.com:" submodule update --init --recursive
  git -C InfiniEmu apply ../infiniemu.patch
fi
cmake -S InfiniEmu -B build -DCMAKE_BUILD_TYPE=Release > build.log
nice cmake --build build -j8 --target capstone lua tiny-aes >> build.log 2>&1 || { tail -20 build.log; exit 1; }
sdl=$(sdl2-config --cflags --libs 2>/dev/null) && sdl="-DHAVE_SDL $sdl" || echo "no SDL2: building without the live window (-w)"
# The emulator proper is compiled in one go, because whole-program optimisation makes it much faster
E=InfiniEmu/src
src=$(ls $E/*.c $E/component/*/*.c $E/peripherals/*.c $E/peripherals/*/*.c $E/lualibs/*.c | grep -v "/main.c\|/wasm.c\|/scheduler.c\|/gdb.c\|/runlog.c\|/pcap.c")
gcc -g -O3 -w -DENCODER -DMAXW=176 -DMAXH=240 -DINTER=0 -c ../cpu_test/vfcodec.c -o build/vfcodec.o
g++ -O2 -w -IInfiniEmu/include -c $E/demangle.cpp -o build/demangle.o
gcc -g -O3 -march=native -flto=8 -std=c11 -D_POSIX_C_SOURCE=200809L -w -fms-extensions -DENABLE_RUNLOG=0 -DENABLE_PCAP=0 \
  -IInfiniEmu/include -IInfiniEmu/lib -IInfiniEmu -IInfiniEmu/lib/capstone/include vfemu.c $src InfiniEmu/lib/littlefs/lfs.c InfiniEmu/lib/littlefs/lfs_util.c \
  build/vfcodec.o build/demangle.o $(find build -name libcapstone.a) $(find build -name liblua.a) $(find build -name "libtiny-aes.a") -o vfemu $sdl -lpng -lm -lstdc++
echo "built vfemu"
