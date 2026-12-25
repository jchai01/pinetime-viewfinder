#!/bin/bash
# Checks the packet-counting code on the PC with simulated packets.
cd "$(dirname "$0")/.."; o=$(mktemp)
g++ -std=c++20 -w -include vector -include cstring -fsanitize=address,undefined -Itest/stub -IInfiniTime/src \
  InfiniTime/src/components/ble/SpeedTestService.cpp test/test.cpp -o $o && $o; r=$?; rm -f $o; exit $r
