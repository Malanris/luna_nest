#!/usr/bin/env bash
# Separate trusted host maintenance step. NOT an API update archive.
set -euo pipefail
export PATH=/usr/sbin:/usr/bin:/sbin:/bin
HERE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
[[ $EUID -eq 0 ]] || { echo 'Run using sudo on the Luna Nest VM.'; exit 1; }
python3 "$HERE/enable_logo_admin.py" "$HERE"
