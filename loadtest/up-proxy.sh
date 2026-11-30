#!/usr/bin/env bash
# Linux host build networking lets RUN steps reach a loopback-only host proxy.
# Runtime containers retain the isolated Compose network.
set -euo pipefail
cd "$(dirname "$0")/.."
export MAVEN_PROXY_HOST="${LOADTEST_PROXY_HOST:-127.0.0.1}"
export MAVEN_PROXY_PORT="${LOADTEST_PROXY_PORT:-12450}"
export MAVEN_PROXY_ENABLED=true
export BUILD_NETWORK=host
export BUILD_HTTP_PROXY="http://${MAVEN_PROXY_HOST}:${MAVEN_PROXY_PORT}"
export HTTP_PROXY="$BUILD_HTTP_PROXY" HTTPS_PROXY="$BUILD_HTTP_PROXY"
export http_proxy="$BUILD_HTTP_PROXY" https_proxy="$BUILD_HTTP_PROXY"
export NO_PROXY=localhost,127.0.0.1,::1 no_proxy=localhost,127.0.0.1,::1
# Both applications use the same image: build once, then start both.
bash loadtest/compose.sh build app-1
exec bash loadtest/compose.sh up -d --no-build
