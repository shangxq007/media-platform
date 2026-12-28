#!/usr/bin/env bash
set -euo pipefail
here=$(cd -- "$(dirname -- "$0")" && pwd -P)
exec python3 -IB "$here/runtime_readiness.py" "$@"
