#!/bin/bash
# run.sh [CLIP.gray]: checks the preview finder, and the phone's encoder against the reference decoder
set -e
cd "$(dirname "$0")"; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; if [ -n "$1" ]; then clip=$(realpath "$1"); else clip=$T/clip.gray; python3 ../../emulator/test/make_clip.py "$clip"; fi
javac -d "$T" ../app/src/Encoder.java ../app/src/Preview.java ../app/src/Finder.java EncoderTest.java PreviewTest.java ShutterTest.java
java -cp "$T" local.viewfinder.ShutterTest
java -cp "$T" local.viewfinder.PreviewTest
gcc -O3 -w -DENCODER -DMAXW=176 -DMAXH=240 -DINTER=0 check.c ../../cpu_test/vfcodec.c -lm -o "$T/check"
head -c 2000000 /dev/urandom > "$T/noise"     # worst case: random pictures, all code paths
for q in 1 20 72 100 127; do java -cp "$T" local.viewfinder.EncoderTest "$clip" "$T/o" $q 200; "$T/check" "$clip" "$T/o" $q; done
java -cp "$T" local.viewfinder.EncoderTest "$T/noise" "$T/o" 40 40; "$T/check" "$T/noise" "$T/o" 40
