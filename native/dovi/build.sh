#!/usr/bin/env bash
# Builds libmorivia_dovi.so for the app's three processors and copies it into app/src/main/jniLibs.
# Needs Rust with the three Android targets (rustup target add ...) and the Android NDK.
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$LOCALAPPDATA/Android/Sdk}"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}"
BIN="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/aarch64-linux-android24-clang.cmd"
export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_LINKER="$BIN/armv7a-linux-androideabi24-clang.cmd"
export CARGO_TARGET_I686_LINUX_ANDROID_LINKER="$BIN/i686-linux-android24-clang.cmd"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
for pair in aarch64-linux-android:arm64-v8a armv7-linux-androideabi:armeabi-v7a i686-linux-android:x86; do
    target="${pair%%:*}"
    abi="${pair##*:}"
    cargo build --release --target "$target"
    mkdir -p "../../app/src/main/jniLibs/$abi"
    cp "target/$target/release/libmorivia_dovi.so" "../../app/src/main/jniLibs/$abi/"
done
