#!/usr/bin/env bash
# Offline source checks and Docker Compose v2 config only. Do not load a
# developer's .env, select a live project or print expanded configuration.
set -euo pipefail
unset CDPATH
cd -P -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
if (( $# )); then
    echo "Usage: scripts/infra-validate.sh" >&2
    exit 2
fi

for script in scripts/{generate-jooq,local-docker-test,infra-validate,smoke-local}.sh; do
    bash -n "$script"
done
for file in Dockerfile remote-render-worker/Dockerfile sandbox-worker/Dockerfile \
            frontend/Dockerfile infra/docker/Dockerfile.ffmpeg-worker; do
    grep -q '^FROM ' "$file" || { echo "Missing FROM in $file" >&2; exit 1; }
done
for file in .dockerignore frontend/.dockerignore scripts/database/compose-roles.sql \
            docs/authentik/blueprint-media-platform-claims.yaml .env.example \
            infra/opentofu/environments/local/{main.tf,variables.tf,terraform.tfvars.example}; do
    [[ -s "$file" && ! -L "$file" ]] || { echo "Missing or unsafe $file" >&2; exit 1; }
done
grep -Eq 'change-me|EXAMPLE_|your-' .env.example || { echo "Check example placeholders" >&2; exit 1; }
for file in .env .env.local infra/lab/rustfs/.env; do
    git check-ignore -q -- "$file" || { echo "Check ignore rules for $file" >&2; exit 1; }
done

check_compose() {
    local file=$1
    shift
    # Inert values scoped to this config command. No inherited Compose overrides.
    env -i PATH="$PATH" POSTGRES_PASSWORD=test-db SPRING_FLYWAY_PASSWORD=test-migration \
        SPRING_DATASOURCE_PASSWORD=test-api WORKER_DATASOURCE_PASSWORD=test-worker \
        APP_JWT_SECRET=test-jwt STRIPE_WEBHOOK_SECRET=test-webhook \
        SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_ISSUER_URI=https://issuer.invalid/ \
        APP_REMOTE_WORKER_API_KEY=test-remote APP_REMOTE_WORKER_INCARNATION_ID=test-id \
        RUSTFS_ACCESS_KEY=test-access RUSTFS_SECRET_KEY=test-secret \
        AUTHENTIK_POSTGRESQL__PASSWORD=test-auth-db AUTHENTIK_SECRET_KEY=test-auth-server \
        docker compose --env-file /dev/null -p mp-config -f "$file" "$@" config --quiet
    echo "Checked $file $*"
}

for file in docker-compose{,.dev,.local-postgres,.authentik}.yml infra/lab/rustfs/docker-compose.yml; do
    check_compose "$file"
done
check_compose docker-compose.dev.yml --profile s3
