#!/bin/bash
# setup.sh [speedtest]   Fetches what the firmware builds need (about 2 GB unpacked, mostly the compiler and SDK): the Arm compiler, Nordic's SDK, Python and
# Node packages into firmware/tools, and InfiniTime 1.16.1 with this project's changes into viewfinder/InfiniTime.
#   speedtest   also fetches InfiniTime for the separate Bluetooth speed test, into firmware/InfiniTime
# Needs git, curl, unzip, bzip2, cmake, make, python3 with venv, npm. For Linux on x86-64. Finished parts are skipped.
set -e
cd "$(dirname "$0")"; T=$PWD/firmware/tools; mkdir -p "$T"; GCC=gcc-arm-none-eabi-10.3-2021.10; SDK=nRF5_SDK_15.3.0_59ac345
[ -d "$T/$GCC" ] || { echo "Arm compiler"; curl -fsSL "https://developer.arm.com/-/media/Files/downloads/gnu-rm/10.3-2021.10/$GCC-x86_64-linux.tar.bz2" -o "$T/gcc.tar.bz2"; tar -xjf "$T/gcc.tar.bz2" -C "$T"; rm "$T/gcc.tar.bz2"; }
[ -d "$T/$SDK" ] || { echo "Nordic SDK"; curl -fsSL "https://nsscprodmedia.blob.core.windows.net/prod/software-and-other-downloads/sdks/nrf5/binaries/nrf5sdk153059ac345.zip" -o "$T/sdk.zip"; mkdir -p "$T/sdk"; unzip -q "$T/sdk.zip" -d "$T/sdk"
  if [ -d "$T/sdk/$SDK" ]; then mv "$T/sdk/$SDK" "$T/"; rmdir "$T/sdk"; else mv "$T/sdk" "$T/$SDK"; fi; rm "$T/sdk.zip"; }
[ -x "$T/venv/bin/adafruit-nrfutil" ] || { echo "Python packages"; python3 -m venv "$T/venv"; "$T/venv/bin/pip" install -q --disable-pip-version-check adafruit-nrfutil cbor click cryptography intelhex pillow; }
[ -d "$T/node/node_modules/lv_font_conv" ] || { echo "Font converter"; mkdir -p "$T/node"; npm install --silent --prefix "$T/node" lv_font_conv@1.5.2; }
infinitime() { # folder, patch
  [ -d "$1" ] && return
  echo "InfiniTime for $2"; git -c advice.detachedHead=false clone -q --depth 1 --branch 1.16.1 --recurse-submodules --shallow-submodules https://github.com/InfiniTimeOrg/InfiniTime.git "$1.part"
  git -C "$1.part" apply --whitespace=nowarn "$PWD/$2"; mv "$1.part" "$1"
}
infinitime viewfinder/InfiniTime viewfinder/viewfinder.patch
[ "$1" != speedtest ] || infinitime firmware/InfiniTime firmware/speedtest.patch
echo "ready: run viewfinder/build.sh, and firmware/build.sh for the speed test"
