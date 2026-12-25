#!/bin/bash
# run.sh [CLIP.gray [FPS]]   Tests the firmware in the emulator, several runs at once, about a minute. Clips come from clip.py;
# without one a made-up clip is used, which needs numpy. Build the emulator and the firmware first.
cd "$(dirname "$0")"; T=$(mktemp -d); trap 'rm -rf "$T"' EXIT; clip=$1; fps=${2:-30}; bad=0; pids=()
[ -n "$clip" ] || { clip=$T/clip.gray; python3 make_clip.py "$clip" || exit 1; }
javac -d "$T" ../../phone/app/src/Encoder.java ../../phone/test/EncoderTest.java && java -cp "$T" local.viewfinder.EncoderTest "$clip" "$T/coded" 72 200 > /dev/null || exit 1
stream() { # name, options for vfemu
  local n=$1; shift; ../vfemu -f ../../viewfinder/out/viewfinder-emu.elf -v "$clip" -F "$fps" -t 20 "$@" > "$T/$n" 2>&1; local c=$?
  echo "$([ $c = 0 ] && echo ok || echo FAILED)  $n: $(grep -oE '"(fps|exact|wrong|delay_ms_median|min_heap)": [0-9.]+' "$T/$n" | tr -d '"' | tr '\n' ' ')"; [ $c = 0 ] || { tail -3 "$T/$n"; return 1; }
}
phone() { local n=$1; shift; local o; o=$(python3 fake_phone.py "$T/coded" "$@"); local c=$?; echo "$([ $c = 0 ] && echo ok || echo FAILED)  $n: $o"; return $c; }
wait_all() { for p in "${pids[@]}"; do wait "$p" || bad=1; done; pids=(); }
# with packet loss some pictures are damaged; the run passes if the stream recovers
stream "44 KBps" & pids+=($!); stream "15 KBps" -r 15 & pids+=($!); stream "coarser pictures" -q 100 & pids+=($!); stream "close, reopen, pause" -x & pids+=($!); wait_all
stream "1% packet loss" -l 1 & pids+=($!); phone "shutter taps" --taps 20 & pids+=($!); phone "shutter taps, 1% packet loss" --taps 20 --loss 1 & pids+=($!); wait_all
exit $bad
