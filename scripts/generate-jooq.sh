#!/usr/bin/env bash
# Retained for the documented scripts/ path. The typed-schema module owns
# isolated PG18 regeneration, migration checks and external staging.
set -euo pipefail
if (( $# )); then
    echo "Use the environment contract in typed-schema-module/regenerate-jooq-schema.sh" >&2
    exit 2
fi
unset CDPATH
cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
exec ./typed-schema-module/regenerate-jooq-schema.sh
