#!/bin/sh
# The same authentication filter covers Actuator and execution endpoints.
set -eu
test -x /usr/bin/bwrap
test -r /app/plugins/ffmpeg-provider-plugin-1.4.0.jar
test -r /app/ffmpeg-runtime-v2.sha256
test -x /opt/media-platform/ffmpeg-v2/ffmpeg
test -x /opt/media-platform/ffmpeg-v2/ffprobe
test -r /opt/media-platform/ffmpeg-v2/font.otf
test -x /opt/media-platform/ffmpeg-v2/lib/ld-linux-x86-64.so.2
test -x /opt/media-platform/ffmpeg-v2/lib/ffmpeg.bin
test -x /opt/media-platform/ffmpeg-v2/lib/ffprobe.bin
test ! -w /app
test ! -w /app/plugins
test ! -w /app/plugins/ffmpeg-provider-plugin-1.4.0.jar
test ! -w /app/ffmpeg-runtime-v2.sha256
runtime=/opt/media-platform/ffmpeg-v2
test "$APP_REMOTE_WORKER_FONT" = "$runtime/font.otf"
test "$APP_REMOTE_WORKER_EXECUTABLES_MEDIA_TRANSCODE_FFMPEG" = "$runtime/ffmpeg"
test "$APP_REMOTE_WORKER_PLUGINS_DIRECTORY" = /app/plugins
awk -v root="$runtime" '$5 == root { count++ } $5 == root && $6 ~ /(^|,)ro(,|$)/ { ok++ } index($5, root "/") == 1 { nested++ } END { exit !(count == 1 && ok == 1 && !nested) }' /proc/self/mountinfo
echo "0ca0f89789b21fa8f3173cd2afa922781ccc49fc633e44703a27680bd37d61aa  /app/ffmpeg-runtime-v2.sha256" | sha256sum --check --strict --status
(
    cd "$runtime"
    test "$(pwd -P)" = "$runtime"
    test -d lib
    entries=$(find . -mindepth 1 -printf x)
    expected=$(wc -l < /app/ffmpeg-runtime-v2.sha256)
    test "${#entries}" -eq "$((expected + 1))"
    invalid=$(find . -mindepth 1 ! -type f ! -path ./lib -printf x)
    test -z "$invalid"
    test ! -L lib
    sha256sum --check --strict --status /app/ffmpeg-runtime-v2.sha256
)
test -n "${APP_REMOTE_WORKER_API_KEY:-}" || exit 1
if [ "${1:-}" = "--start" ]; then
    exec java ${JAVA_OPTS:-} -jar /app/app.jar
fi
test "$#" -eq 0
case "${SERVER_SSL_ENABLED:-false}" in
  true)
    test -f "${APP_REMOTE_WORKER_HEALTH_CA:?missing health trust anchor}"
    test -r "$APP_REMOTE_WORKER_HEALTH_CA"
    set -- --cacert "$APP_REMOTE_WORKER_HEALTH_CA" https://127.0.0.1:8090/actuator/health ;;
  false) set -- http://127.0.0.1:8090/actuator/health ;;
  *) exit 1 ;;
esac
status=$(printf 'X-Worker-Api-Key: %s\n' "$APP_REMOTE_WORKER_API_KEY" |
  curl -q -fsS --noproxy '*' --max-time 2 --header @- --output /dev/null --write-out '%{http_code}' "$@")
test "$status" = 200
