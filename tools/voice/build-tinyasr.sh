#!/usr/bin/env bash
# Build the GPL TinyASR engine and bundled offline RU/EN/UK language pack.
# Linux x86_64 / WSL, Rust 1.101.0, Android NDK r28c. No runtime network.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
PIN=8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0
WORK="${TINYASR_BUILD_DIR:-$ROOT/build/tinyasr}"
SRC="${TINYASR_SOURCE_DIR:-$WORK/source}"
NDK="${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK r28c directory}"
TOOL="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
mkdir -p "$WORK"
if [[ ! -d "$SRC/.git" ]]; then
    git clone --no-checkout --filter=blob:none https://github.com/dkaraush/tinyasr.git "$SRC"
    git -C "$SRC" sparse-checkout init --no-cone
    git -C "$SRC" sparse-checkout set --no-cone '/Cargo.toml' '/LICENSE' '/LICENSE-EXCEPTION.md' '/README.md' '/include/' '/src/' '/models/en-ru-uk.tzf.gz' '/models/silero_vad.onnx.gz'
    git -C "$SRC" checkout --detach "$PIN"
fi
[[ "$(git -C "$SRC" rev-parse HEAD)" == "$PIN" ]]
(cd "$SRC" && sha256sum -c <<'HASH'
5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53  models/en-ru-uk.tzf.gz
4f4fd094f7d05a852d037c5c190c91fd2c0b87047f4f788da63ad7322e7fbc13  models/silero_vad.onnx.gz
HASH
)
export CARGO_TARGET_DIR="$WORK/target"
OUT="$ROOT/app/src/main/jniLibs"
ASSETS="$ROOT/app/src/main/assets/tinyasr"
mkdir -p "$ASSETS"
cp "$SRC/models/en-ru-uk.tzf.gz" "$SRC/models/silero_vad.onnx.gz" "$ASSETS/"
cp "$SRC/LICENSE" "$ASSETS/LICENSE-TinyASR.txt"
cp "$SRC/LICENSE-EXCEPTION.md" "$ASSETS/LICENSE-EXCEPTION.md"
for pair in aarch64-linux-android:arm64-v8a:aarch64-linux-android x86_64-linux-android:x86_64:x86_64-linux-android armv7-linux-androideabi:armeabi-v7a:armv7a-linux-androideabi i686-linux-android:x86:i686-linux-android; do
    IFS=: read -r target abi clang <<<"$pair"
    rustup target add --toolchain 1.101.0 "$target"
    var="CARGO_TARGET_$(echo "$target" | tr '[:lower:]-' '[:upper:]_')_LINKER"
    export "$var=$TOOL/${clang}23-clang"
    if [[ "$target" == armv7-linux-androideabi ]]; then
        export CARGO_TARGET_ARMV7_LINUX_ANDROIDEABI_RUSTFLAGS="-C target-feature=+neon,+vfp3"
    fi
    cargo +1.101.0 build --manifest-path "$SRC/Cargo.toml" --release --features c-api --target "$target"
    mkdir -p "$OUT/$abi"
    "$TOOL/${clang}23-clang" -shared -fPIC -O2 -Wall -Wextra -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL -Wl,--no-undefined \
      -I"$SRC/include" "$ROOT/tools/voice/bridge.c" "$CARGO_TARGET_DIR/$target/release/libtinyasr.a" \
      -ldl -lm -llog -o "$OUT/$abi/libnest_voice.so"
    "$TOOL/llvm-strip" --strip-unneeded "$OUT/$abi/libnest_voice.so"
done
