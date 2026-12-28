#!/bin/sh
# The same authentication filter covers Actuator and execution endpoints.
set -eu
test -x /usr/bin/bwrap
test -r /app/plugins/ffmpeg-provider-plugin-1.4.0.jar
test -r /app/ffmpeg-runtime-v2.sha256
test -x /opt/media-platform/ffmpeg-v2/ffmpeg
test -x /opt/media-platform/ffmpeg-v2/ffprobe
test -r /opt/media-platform/ffmpeg-v2/font.otf
test -n "${APP_REMOTE_WORKER_API_KEY:-}" || exit 1
printf 'X-Worker-Api-Key: %s\n' "$APP_REMOTE_WORKER_API_KEY" |
  curl -fsS --max-time 2 --header @- http://127.0.0.1:8090/actuator/health >/dev/null
