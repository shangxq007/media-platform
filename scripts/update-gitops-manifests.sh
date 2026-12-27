#!/usr/bin/env bash
# REGISTRY=... IMAGE_TAG=... ./scripts/update-gitops-manifests.sh staging|production
# One lock covers rendering, artifact creation and GitOps publication.
set -euo pipefail
[[ ! -L "$0" ]] || exit 2
exec python3 -I -B "$(dirname -- "$0")/../k8s/gitops_refresh.py" update "$@"
