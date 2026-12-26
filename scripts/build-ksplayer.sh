#!/bin/bash
# Makes Engines/KSPlayer/out/MoriviaKS.xcframework: KSPlayer (GPL-3.0) with its own FFmpeg inside one framework.
# Run it before xcodegen makes the app's project. It does nothing when the finished framework is there already.
#
# KSPlayer is taken at the last commit that has all of its source; from 8 October 2026 its free version is a finished
# binary without source, which cannot go into an app under the GPL.
set -euo pipefail
cd "$(dirname "$0")/../Engines/KSPlayer"

KSPLAYER_URL=https://github.com/kingslay/KSPlayer.git
KSPLAYER_COMMIT=be7f60d3b94a0941c643fe8699113cfce4f08e83
FFMPEGKIT_URL=https://github.com/kingslay/FFmpegKit.git
FFMPEGKIT_TAG=6.1.5

OUT=out/MoriviaKS.xcframework
STAMP=out/made-from.txt
FROM="$KSPLAYER_COMMIT $FFMPEGKIT_TAG $(cat project.yml exports.txt Sources/*.swift | shasum -a 256 | cut -d' ' -f1)"
if [ -d "$OUT" ] && [ "$(cat "$STAMP" 2>/dev/null)" = "$FROM" ]; then
  echo "MoriviaKS.xcframework is there already."
  exit 0
fi

rm -rf work out
mkdir -p work out
# One commit of each, without their histories: FFmpegKit's is several gigabytes.
fetch() {
  local url="$1" what="$2" folder="$3"
  git init -q "$folder"
  git -C "$folder" fetch -q --depth 1 "$url" "$what"
  git -C "$folder" checkout -q FETCH_HEAD
}
fetch "$KSPLAYER_URL" "$KSPLAYER_COMMIT" work/KSPlayer
fetch "$FFMPEGKIT_URL" "refs/tags/$FFMPEGKIT_TAG" work/FFmpegKit
[ "$(git -C work/KSPlayer rev-parse HEAD)" = "$KSPLAYER_COMMIT" ]
# The only change to KSPlayer: its FFmpeg is the one just fetched.
sed -i '' 's|\.package(url: "https://github.com/kingslay/FFmpegKit.git", from: "[0-9.]*")|.package(path: "../FFmpegKit")|' work/KSPlayer/Package.swift
grep -q 'package(path: "../FFmpegKit")' work/KSPlayer/Package.swift

# KSPlayer's shaders need Apple's Metal compiler, which Xcode 26 no longer brings with it.
xcrun metal --version >/dev/null 2>&1 || xcodebuild -downloadComponent MetalToolchain

xcodegen generate --quiet

make() {
  local sdk="$1" destination="$2"
  xcodebuild build \
    -project MoriviaKS.xcodeproj -scheme MoriviaKS -configuration Release \
    -sdk "$sdk" -destination "$destination" -derivedDataPath "work/$sdk" \
    ONLY_ACTIVE_ARCH=NO CODE_SIGNING_ALLOWED=NO > "out/$sdk.log" 2>&1 || true
  if ! grep -q "\*\* BUILD SUCCEEDED \*\*" "out/$sdk.log"; then
    grep -E "error|BUILD" "out/$sdk.log" | sort -u | head -60
    exit 1
  fi
}
make appletvos 'generic/platform=tvOS'
make appletvsimulator 'generic/platform=tvOS Simulator'

# Xcode puts the files a package brings with it into an app but not into a framework. KSPlayer looks for its shaders in the
# framework its code lies in, so its bundle goes there.
for sdk in appletvos appletvsimulator; do
  products="work/$sdk/Build/Products/Release-$sdk"
  ls -d "$products"/*.bundle
  cp -R "$products/KSPlayer_KSPlayer.bundle" "$products/MoriviaKS.framework/"
done

xcodebuild -create-xcframework \
  -framework "work/appletvos/Build/Products/Release-appletvos/MoriviaKS.framework" \
  -framework "work/appletvsimulator/Build/Products/Release-appletvsimulator/MoriviaKS.framework" \
  -output "$OUT"

# KSPlayer's shaders must lie inside the framework, and none of its FFmpeg may be seen from outside it.
for framework in "$OUT"/*/MoriviaKS.framework; do
  [ -e "$framework/KSPlayer_KSPlayer.bundle/default.metallib" ] || { echo "No shaders in $framework"; ls "$framework"; exit 1; }
  if nm -gU "$framework/MoriviaKS" 2>/dev/null | grep -E " _(av|sws|swr|ass|vk)_?[a-z]" | head -5 | grep .; then
    echo "FFmpeg can be seen from outside $framework"
    exit 1
  fi
  echo "$framework: $(lipo -archs "$framework/MoriviaKS"), $(du -sh "$framework" | cut -f1)"
done
echo "$FROM" > "$STAMP"
rm -rf work
