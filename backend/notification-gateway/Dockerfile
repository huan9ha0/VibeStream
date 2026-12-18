FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /build
COPY docker/ docker/
COPY notification-gateway/pom.xml .
COPY notification-gateway/src src
RUN --mount=type=cache,target=/root/.m2 sh docker/maven-build.sh verify

FROM eclipse-temurin:21-jre-jammy
COPY --from=build /build/target/notification-gateway-1.0.jar /app/gateway.jar
USER 10001
EXPOSE 8080
ENTRYPOINT ["java","-jar","/app/gateway.jar"]
