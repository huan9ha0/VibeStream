FROM maven:3.9.11-eclipse-temurin-21 AS build
ARG MAVEN_PROXY_ENABLED=false
ARG MAVEN_PROXY_HOST=127.0.0.1
ARG MAVEN_PROXY_PORT=12450
WORKDIR /build
COPY docker/ /build/docker/
COPY pom.xml .
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 \
    sh docker/maven-build.sh verify -Dtest='!VibeStreamApplicationTests'

FROM eclipse-temurin:21-jre-jammy
ARG INSTALL_FFMPEG=true
RUN set -eu; \
    packages=""; \
    case "$INSTALL_FFMPEG" in true) packages="ffmpeg" ;; false) ;; *) exit 2 ;; esac; \
    if ! command -v curl >/dev/null 2>&1; then packages="$packages curl"; fi; \
    if [ -n "$packages" ]; then \
        apt-get -o Acquire::Retries=3 -o Acquire::http::Timeout=30 -o Acquire::https::Timeout=30 update; \
        apt-get -o Acquire::Retries=3 -o Acquire::http::Timeout=30 -o Acquire::https::Timeout=30 \
            install -y --no-install-recommends $packages; \
        rm -rf /var/lib/apt/lists/*; \
    fi; \
    useradd --uid 10001 --create-home app
WORKDIR /app
COPY --from=build /build/target/vibestream-backend-0.0.1-SNAPSHOT.jar app.jar
USER app
EXPOSE 8080 9090
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
