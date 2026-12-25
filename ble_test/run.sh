#!/bin/bash
# run.sh SECS OUT.json MODE...   MODE = psm:mtu:phy   (gatt=0:247:2  small window=193:247:2  large window=195:247:2  last digit 1 = 1M PHY)
cd "$(dirname "$0")"; secs=$1; out=$2; shift 2
adb logcat -c
timeout $(( ($secs + 30) * $# + 5 )) /usr/bin/python3 -u receiver.py --runs $# --timeout $(( ($secs + 30) * $# )) --json "$out" & rx=$!
sleep 1.5
for m in "$@"; do IFS=: read -r psm mtu phy <<<"$m"; echo "== psm $psm mtu $mtu phy $phy"
  adb shell input keyevent WAKEUP
  adb shell am start -n local.bletest/.Main --ei psm $psm --ei mtu $mtu --ei phy $phy --ei secs $secs --ez watch false >/dev/null 2>&1
  n=$(adb logcat -d -s BLETEST:I | grep -c "stopped: done\|ERROR")
  for i in $(seq $((secs + 28))); do sleep 1; [ $(adb logcat -d -s BLETEST:I | grep -c "stopped: done\|ERROR") -gt $n ] && break; done
done
sleep 3; kill $rx 2>/dev/null; adb logcat -d -s BLETEST:I | grep -v "^---" | cut -c7-14,40-
