#!/bin/bash
# Starts the Apple TV simulator, installs the simulator build and takes screenshots,
# so each build can be looked at without an Apple TV or a Mac.
set -euo pipefail
APP="$1"   # simulator build of MoriviaTV.app
OUT="$2"   # folder for the pictures
mkdir -p "$OUT"

runtime=$(xcrun simctl list runtimes -j | python3 -c '
import json, sys
rs = [r for r in json.load(sys.stdin)["runtimes"] if r.get("platform") == "tvOS" and r.get("isAvailable")]
rs.sort(key=lambda r: [int(x) for x in r["version"].split(".")])
print(rs[-1]["identifier"] if rs else "")')
if [ -z "$runtime" ]; then
  xcodebuild -downloadPlatform tvOS
  runtime=$(xcrun simctl list runtimes -j | python3 -c '
import json, sys
rs = [r for r in json.load(sys.stdin)["runtimes"] if r.get("platform") == "tvOS" and r.get("isAvailable")]
print(rs[-1]["identifier"])')
fi
devtype=$(xcrun simctl list devicetypes -j | python3 -c '
import json, sys
ts = [t for t in json.load(sys.stdin)["devicetypes"] if "Apple TV" in t["name"]]
best = [t for t in ts if "4K" in t["name"] and "1080p" in t["name"]] or [t for t in ts if "4K" in t["name"]] or ts
print(best[-1]["identifier"])')
udid=$(xcrun simctl create "MoriviaTV" "$devtype" "$runtime")
xcrun simctl boot "$udid"
xcrun simctl bootstatus "$udid" -b
xcrun simctl install "$udid" "$APP"

shoot() {
  local name="$1"; shift
  xcrun simctl terminate "$udid" com.morivia.tv 2>/dev/null || true
  xcrun simctl launch "$udid" com.morivia.tv "$@"
  sleep 6
  xcrun simctl io "$udid" screenshot "$OUT/$name.png"
}

shoot 01-loading-original -last_theme original
shoot 02-loading-amber -last_theme amber
shoot 03-loading-white -last_theme white
xcrun simctl shutdown "$udid" || true
ls -l "$OUT"
