#!/usr/bin/env bash
# Build both modules without erasing one module's staged output.
set -euo pipefail
cd -- "$(dirname -- "$0")"
if [[ ! -f app/src/main/jniLibs/arm64-v8a/libnest_voice.so || ! -f app/src/main/jniLibs/armeabi-v7a/libnest_voice.so || ! -f app/src/main/jniLibs/x86/libnest_voice.so || ! -f app/src/main/jniLibs/x86_64/libnest_voice.so || ! -f app/src/main/assets/tinyasr/en-ru-uk.tzf.gz || ! -f app/src/main/assets/tinyasr/silero_vad.onnx.gz ]]; then
    bash tools/voice/build-tinyasr.sh
fi
./gradlew :app:assembleFossRelease :wear:assembleRelease "$@"
printf '%s\n' 'Unsigned APKs built. See docs/luna-nest/release.md for signing.'
