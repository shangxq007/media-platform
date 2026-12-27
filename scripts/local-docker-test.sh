#!/usr/bin/env bash
# By default only validate inputs. --run exercises the dev API with its own
# database and migration. Preserve evidence, stopped containers and volumes.
set -euo pipefail
unset CDPATH
cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
if (( $# == 0 )); then
    exec ./scripts/infra-validate.sh
fi
if (( $# != 1 )) || [[ $1 != --run ]]; then
    echo "Usage: scripts/local-docker-test.sh [--run]" >&2
    exit 2
fi
# Never accept an existing project, remote engine, profile or file override.
if [[ -n ${!COMPOSE_@} || -n ${!DOCKER_@} || -n ${!BUILDX_@} || -n ${BUILDKIT_HOST-} ||
      ${SPRING_PROFILES_ACTIVE-dev} != dev ]]; then
    echo "Refusing inherited Docker, Compose, builder or profile settings" >&2
    exit 2
fi
git check-ignore -q -- .env || { echo "Check .env ignore rules" >&2; exit 1; }
project="mp-smoke-$(python3 -c 'import secrets; print(secrets.token_hex(16))')"
[[ "$project" =~ ^mp-smoke-[a-f0-9]{32}$ ]] || exit 1
file="$PWD/docker-compose.dev.yml"
engine=(docker --host unix:///var/run/docker.sock)
compose=("${engine[@]}" compose --env-file /dev/null -p "$project" -f "$file")
"${compose[@]}" config --quiet

# Check both Compose labels and resource names, including unlabelled storage.
for kind in container volume network; do
    args=("$kind" ls --quiet)
    if [[ $kind == container ]]; then args+=(--all); fi
    for filter in "label=com.docker.compose.project=$project" "name=$project"; do
        found=$("${engine[@]}" "${args[@]}" --filter "$filter")
        if [[ -n $found ]]; then
            echo "Refusing a project with existing resources" >&2
            exit 1
        fi
    done
done

# Verify the whole running set before stopping anything. Never stop by name
# or use a project-wide teardown if a label, path or ownership check fails.
read_owned() {
    local ids id owner
    app_id='' db_id='' migration_id=''
    ids=$("${engine[@]}" container ls --quiet --no-trunc \
        --filter "label=com.docker.compose.project=$project") || return 1
    [[ -n $ids ]] || return 0
    while IFS= read -r id; do
        [[ $id =~ ^[a-f0-9]{64}$ ]] || return 1
        owner=$("${engine[@]}" container inspect --format \
            '{{index .Config.Labels "com.docker.compose.project"}}|{{index .Config.Labels "com.docker.compose.project.config_files"}}|{{index .Config.Labels "com.docker.compose.service"}}' \
            "$id") || return 1
        case "$owner" in
            "$project|$file|app") [[ -z $app_id ]] || return 1; app_id=$id ;;
            "$project|$file|db") [[ -z $db_id ]] || return 1; db_id=$id ;;
            "$project|$file|migrate") [[ -z $migration_id ]] || return 1; migration_id=$id ;;
            *) return 1 ;;
        esac
    done <<< "$ids"
}

stop_owned() {
    local id
    read_owned || return 1
    if [[ -n ${expected_ids-} && "$app_id:$db_id:$migration_id" != "$expected_ids" ]]; then
        return 1
    fi
    for id in "$app_id" "$migration_id" "$db_id"; do
        [[ -n $id ]] || continue
        "${engine[@]}" container stop "$id" >/dev/null || return 1
    done
}

finish() {
    local rc=$?
    if ! stop_owned; then
        echo "Could not safely stop all owned containers. Inspect project $project." >&2
        exit 1
    fi
    exit "$rc"
}
echo "Private project $project. Retaining stopped containers, network and volumes."
trap finish EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
"${compose[@]}" up --build --wait --wait-timeout 120 app
if ! read_owned || [[ -z $app_id || -z $db_id || -n $migration_id ]]; then
    trap - EXIT
    echo "Cannot establish ownership of the running API and database. Inspect project $project." >&2
    exit 1
fi
expected_ids="$app_id:$db_id:$migration_id"
endpoint=$("${compose[@]}" port app 8080)
[[ $endpoint == 127.0.0.1:8080 ]] || { echo "Unexpected app binding" >&2; exit 1; }
./scripts/smoke-local.sh "http://$endpoint"
