#!/usr/bin/env bash
# Anonymous read-only probes. Do not follow redirects or inherit proxy or curl settings.
set -euo pipefail
origin="${1-http://localhost:8080}"
if (( $# > 1 )) || [[ ! "$origin" =~ ^http://(127[.]0[.]0[.]1|localhost):([1-9][0-9]{0,4})$ ]] || (( BASH_REMATCH[2] > 65535 )); then
    echo 'Expected http://localhost:PORT or http://127.0.0.1:PORT' >&2
    exit 2
fi
probe() {
    curl -q --noproxy '*' --resolve "localhost:$port:127.0.0.1" --silent --show-error \
        --connect-timeout 2 --max-time 5 "$@" "$origin$path"
}

port="${BASH_REMATCH[2]}"
for path in /healthz /readyz; do
    probe --fail --write-out '\n%{http_code}' | python3 -IB -c '
import json, sys
body, _, code = sys.stdin.read().rpartition(chr(10))
if code != "200" or json.loads(body).get("status") != "ok":
    raise SystemExit("Service is unhealthy or degraded")'
    echo "$path OK"
done

for path in /api/me/projects /api/render-jobs; do
    status=$(probe --output /dev/null --write-out '%{http_code}')
    case "$status" in
        401|403) echo "$path denied to anonymous callers ($status)" ;;
        *) echo "$path expected anonymous denial, got $status" >&2; exit 1 ;;
    esac
done
