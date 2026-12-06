#!/usr/bin/env bash
# Regenerate fixtures/golden/*.json using native LiteParse inside the proot Debian
# container (the known-good oracle). Requires liteparse + ocria-nano models already
# installed there: `pip install liteparse && lit models pull ocria-nano`.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
proot-distro login debian -- bash -lc "cd '$ROOT' && python3 scripts/gen-golden.py"
