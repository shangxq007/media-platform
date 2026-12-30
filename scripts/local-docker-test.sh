#!/usr/bin/env bash
# Launch a separate local project. Retain its volumes even on failure.
set -euo pipefail
cd "$(dirname "$0")/.."
test -f .env.example
git check-ignore -q .env
case "$(docker context inspect --format '{{.Endpoints.docker.Host}}')" in
    unix:///*) ;;
    *) echo 'A local Docker socket is required' >&2; exit 1 ;;
esac
if [[ -n "${DOCKER_HOST:-}" && "${DOCKER_HOST:-}" != unix:///* ]]; then
    echo 'Remote Docker hosts are unsupported' >&2
    exit 1
fi

project="mp-smoke-$(cat /proc/sys/kernel/random/uuid)"
compose_test() {
    docker compose --project-name "$project" -f "$PWD/docker-compose.yml" "$@"
}
compose_test config --quiet
existing=$(compose_test ps -aq)
[[ -z "$existing" ]]
echo "Starting $project on a private host. Named volumes will be retained."
trap 'compose_test down || exit 1' EXIT
compose_test up -d --build
deadline=$((SECONDS + 120))
until curl -q --noproxy '*' -fs --max-time 3 http://127.0.0.1:8080/healthz -o /dev/null; do
    if (( SECONDS >= deadline )); then
        echo 'Application did not start within 120 seconds' >&2
        exit 1
    fi
    sleep 2
done
[[ -n "$(compose_test ps --status running -q app)" ]]
bash scripts/smoke-local.sh http://127.0.0.1:8080
