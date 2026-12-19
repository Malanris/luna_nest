#!/usr/bin/env bash
# Build both modules without erasing one module's staged output.
set -euo pipefail
cd -- "$(dirname -- "$0")"
./gradlew :app:assembleFossRelease :wear:assembleRelease "$@"
printf '%s\n' 'Unsigned APKs built. See docs/luna-nest/release.md for signing.'
