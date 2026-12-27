#!/usr/bin/env bash
# REGISTRY=... IMAGE_TAG=... ./scripts/render-k8s-manifests.sh staging|production
# Write only build/k8s/<environment>. See gitops_refresh.py for host requirements.
set -euo pipefail
[[ ! -L "$0" ]] || exit 2
exec python3 -I -B "$(dirname -- "$0")/gitops_refresh.py" render "$@"
