#!/bin/bash
# Packs a built, unsigned MoriviaTV.app into the two files Oscar installs from:
#   MoriviaTV-v<version>.Sideload.ipa    app id com.morivia.tv.dev (can sit beside the other one)
#   MoriviaTV-v<version>.Sideloadly.ipa  app id com.morivia.tv
# Both are unsigned; the sideloading tool signs them with the viewer's own Apple ID.
set -euo pipefail
APP="$1"      # path to MoriviaTV.app
OUT="$2"      # folder for the .ipa files
VERSION=$(/usr/libexec/PlistBuddy -c "Print :CFBundleShortVersionString" "$APP/Info.plist")
mkdir -p "$OUT"
OUT=$(cd "$OUT" && pwd)

pack() {
  local suffix="$1" bundle_id="$2"
  local work
  work=$(mktemp -d)
  mkdir -p "$work/Payload"
  ditto "$APP" "$work/Payload/MoriviaTV.app"
  /usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $bundle_id" "$work/Payload/MoriviaTV.app/Info.plist"
  # Any app extensions follow the app's id.
  if [ -d "$work/Payload/MoriviaTV.app/PlugIns" ]; then
    for ext in "$work/Payload/MoriviaTV.app/PlugIns"/*.appex; do
      [ -e "$ext" ] || continue
      local old
      old=$(/usr/libexec/PlistBuddy -c "Print :CFBundleIdentifier" "$ext/Info.plist")
      /usr/libexec/PlistBuddy -c "Set :CFBundleIdentifier $bundle_id.${old##*.}" "$ext/Info.plist"
    done
  fi
  # Leftover signatures would make the sideloading tool refuse the file.
  find "$work/Payload" -name "_CodeSignature" -type d -prune -exec rm -rf {} +
  find "$work/Payload" -name "embedded.mobileprovision" -delete
  (cd "$work" && zip -qry "$OUT/MoriviaTV-v$VERSION.$suffix.ipa" Payload)
  rm -rf "$work"
}

pack Sideload com.morivia.tv.dev
pack Sideloadly com.morivia.tv
ls -l "$OUT"
