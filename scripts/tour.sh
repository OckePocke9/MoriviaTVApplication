#!/bin/bash
# Trial only: runs the walk through the app (Tour/) in the simulator that screenshots.sh made and gathers its pictures.
set -uo pipefail
OUT="$1"
mkdir -p "$OUT"
rm -rf /tmp/morivia-tour
udid=$(xcrun simctl list devices -j | python3 -c '
import json, sys
found = [d["udid"] for ds in json.load(sys.stdin)["devices"].values() for d in ds if d["name"] == "MoriviaTV"]
print(found[-1] if found else "")')
xcrun simctl boot "$udid" 2>/dev/null || true
xcrun simctl bootstatus "$udid" -b
# The test films, for the players.
python3 "$(dirname "$0")/films.py" trial/files 8765 > build/films.log 2>&1 &
films=$!
trap 'kill $films 2>/dev/null' EXIT
# A clean start: nothing of the pictures taken before.
xcrun simctl uninstall "$udid" com.morivia.tv 2>/dev/null || true
xcodebuild ${TOUR_ACTION:-test} -project MoriviaTV.xcodeproj -scheme MoriviaTour -configuration Debug \
  -destination "id=$udid" -derivedDataPath build/sim -parallel-testing-enabled NO ${TOUR_ONLY:+-only-testing:MoriviaTour/Tour/$TOUR_ONLY} \
  MORIVIA_ACCOUNT_URL="$MORIVIA_ACCOUNT_URL" MORIVIA_ACCOUNT_KEY="$MORIVIA_ACCOUNT_KEY" \
  MORIVIA_TRAKT_ID="$MORIVIA_TRAKT_ID" MORIVIA_TRAKT_SECRET="$MORIVIA_TRAKT_SECRET" \
  MORIVIA_SIMKL_ID="$MORIVIA_SIMKL_ID" MORIVIA_MDBLIST_ID="$MORIVIA_MDBLIST_ID" \
  CODE_SIGNING_ALLOWED=YES CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="-" AD_HOC_CODE_SIGNING_ALLOWED=YES \
  > build/tour.log 2>&1
grep -E "error:|Test Case|TEST (SUCCEEDED|FAILED)|crashed" build/tour.log | tail -40
echo "TOUR-BEGIN"
cat /tmp/morivia-tour/tour.txt 2>/dev/null
echo "TOUR-END"
echo "PLAY-BEGIN"
cut -c1-1200 /tmp/morivia-tour/play.txt 2>/dev/null
echo "PLAY-END"
cp /tmp/morivia-tour/*.png "$OUT"/ 2>/dev/null
# What the app itself says when it goes down.
ls ~/Library/Logs/DiagnosticReports/MoriviaTV* 2>/dev/null | tail -3 | while read -r f; do echo "CRASH $f"; head -c 9000 "$f"; echo; done
exit 0
