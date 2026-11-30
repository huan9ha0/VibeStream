#!/bin/sh
set -eu
: "${MAVEN_PROXY_ENABLED:=false}"
: "${MAVEN_PROXY_HOST:=127.0.0.1}"
: "${MAVEN_PROXY_PORT:=12450}"
case "$MAVEN_PROXY_ENABLED" in true|false) ;; *) exit 2 ;; esac
case "$MAVEN_PROXY_HOST" in ''|*[!a-zA-Z0-9.-]*) exit 2 ;; esac
case "$MAVEN_PROXY_PORT" in ''|*[!0-9]*) exit 2 ;; esac
[ "$MAVEN_PROXY_PORT" -ge 1 ] && [ "$MAVEN_PROXY_PORT" -le 65535 ]
# Render numeric/boolean fields before Maven parses settings.xml.
sed -e "s|@PROXY_ENABLED@|$MAVEN_PROXY_ENABLED|g" \
    -e "s|@PROXY_HOST@|$MAVEN_PROXY_HOST|g" \
    -e "s|@PROXY_PORT@|$MAVEN_PROXY_PORT|g" \
    "$(dirname "$0")/maven-settings.xml" > /tmp/vibestream-maven-settings.xml
exec mvn -B -s /tmp/vibestream-maven-settings.xml "$@"
