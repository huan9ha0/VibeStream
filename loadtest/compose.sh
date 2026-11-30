#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Compose can build with the Engine backend when the optional buildx plugin is absent.
export COMPOSE_BAKE="${COMPOSE_BAKE:-false}"
exec docker compose --env-file infra/loadtest/.env -f infra/loadtest/compose.yaml "$@"
