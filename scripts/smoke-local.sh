#!/usr/bin/env bash
# Anonymous, read-only HTTP probes. The authenticated application scenarios
# require their own controlled launcher, project and account.
set -euo pipefail
base=${1-http://127.0.0.1:8080}
if (( $# > 1 )) || [[ ! "$base" =~ ^http://(localhost|127\.0\.0\.1):([1-9][0-9]{0,4})$ ]] ||
    (( BASH_REMATCH[2] > 65535 )); then
    echo "Expected http://127.0.0.1:PORT or http://localhost:PORT" >&2
    exit 2
fi
base="http://127.0.0.1:${BASH_REMATCH[2]}"
# Ignore curlrc, proxy settings and redirects. Never print response bodies.
fetch() {
    curl --disable --noproxy '*' --silent --show-error --connect-timeout 3 --max-time 10 "$@"
}
for path in healthz readyz; do
    # /readyz returns HTTP 200 even when dependencies are degraded.
    fetch --fail --write-out $'\n%{http_code}' "$base/$path" | python3 -c '
import json, sys
body, _, code = sys.stdin.read().rpartition("\n")
if code != "200" or json.loads(body).get("status") != "ok":
    sys.exit("Unhealthy local service")
'
    echo "PASS /$path"
done
for path in actuator/health actuator/info actuator/metrics v3/api-docs/public-v1 v3/api-docs/actuator; do
    code=$(fetch -o /dev/null --write-out '%{http_code}' "$base/$path")
    [[ "$code" == 200 ]] || { echo "Unexpected status $code for /$path" >&2; exit 1; }
    echo "PASS /$path"
done
# Both JWT and OIDC chains require authentication on these routes. An
# anonymous denial tests the boundary, not handler existence or business data.
for path in metrics/summary api/render/presets api/identity/session api/billing/me/plan; do
    code=$(fetch -o /dev/null --write-out '%{http_code}' "$base/$path")
    [[ "$code" == 401 || "$code" == 403 ]] || { echo "Expected denial for /$path" >&2; exit 1; }
    echo "PASS anonymous denial /$path"
done
