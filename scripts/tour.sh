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
  -destination "id=$udid" -derivedDataPath build/sim -parallel-testing-enabled NO $(for t in ${TOUR_ONLY//,/ }; do echo "-only-testing:MoriviaTour/Tour/$t"; done) \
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
# What the app itself says when it goes down: the thread that fell, and the messages of the libraries.
cat > /tmp/crash.py <<'PY'
import json, sys
for path in sys.argv[1:]:
    print("CRASH", path.split("/")[-1])
    try:
        d = json.loads(open(path).read().split("\n", 1)[1])
    except Exception as e:
        print("unreadable", e); continue
    print("exception", json.dumps(d.get("exception")))
    print("asi", json.dumps(d.get("asi")))
    images = d.get("usedImages", [])
    def show(frames):
        for f in frames[:40]:
            i = f.get("imageIndex", -1)
            name = images[i].get("name", "?") if 0 <= i < len(images) else "?"
            print("   ", name, f.get("symbol", hex(f.get("imageOffset", 0))), "+", f.get("symbolLocation", 0), f.get("sourceFile", ""), f.get("sourceLine", ""))
    if d.get("lastExceptionBacktrace"): print("last exception"); show(d["lastExceptionBacktrace"])
    n = d.get("faultingThread", 0)
    t = d["threads"][n]
    print("thread", n, t.get("name", ""), t.get("queue", "")); show(t.get("frames", []))
PY
ls ~/Library/Logs/DiagnosticReports/MoriviaTV* 2>/dev/null | tail -4 | tr '\n' '\0' | xargs -0 python3 /tmp/crash.py
grep -E "failed assertion|Fatal error|MTLReportFailure|Validation" build/tour.log | sort -u | head -20
exit 0
