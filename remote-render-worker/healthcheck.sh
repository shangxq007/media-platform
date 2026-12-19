#!/bin/sh
# The same authentication filter covers Actuator and execution endpoints.
set -eu
test -n "${APP_REMOTE_WORKER_API_KEY:-}" || exit 1
printf 'X-Worker-Api-Key: %s\n' "$APP_REMOTE_WORKER_API_KEY" |
  curl -fsS --max-time 2 --header @- http://127.0.0.1:8090/actuator/health >/dev/null
