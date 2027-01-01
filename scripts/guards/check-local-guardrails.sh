#!/bin/sh
# Inspect the complete index at commit time, or exactly the checked-out CI commit.
set -eu
root=$(git rev-parse --show-toplevel)
cd "$root"
exec python3 -IB scripts/guards/root_admission.py "$@"
