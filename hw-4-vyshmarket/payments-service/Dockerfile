# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-21@sha256:3a4ab3276a087bf276f79cae96b1af04f53731bec53fb2e651aca79e4b10211e AS build
WORKDIR /workspace

COPY pom.xml ./
COPY contracts/pom.xml contracts/pom.xml
COPY messaging/pom.xml messaging/pom.xml
COPY orders-service/pom.xml orders-service/pom.xml
COPY payments-service/pom.xml payments-service/pom.xml
COPY gateway/pom.xml gateway/pom.xml
COPY contracts/src contracts/src
COPY messaging/src messaging/src
COPY payments-service/src payments-service/src
COPY docker/HealthCheck.java docker/HealthCheck.java

RUN javac --release 21 -d /healthcheck docker/HealthCheck.java
RUN --mount=type=cache,id=vyshmarket-hw4-maven,target=/root/.m2,sharing=locked \
    mvn -B -ntp -pl payments-service -am -Dmaven.test.skip=true -DskipITs package

FROM eclipse-temurin:21-jre@sha256:29a28010cbba870b62ada5c495c258393aef8476c9ba886059de4901024bbd6b
RUN mkdir -p /app && chown 10001:10001 /app
WORKDIR /app
COPY --from=build --chown=10001:10001 /workspace/payments-service/target/app.jar /app/app.jar
COPY --from=build --chown=10001:10001 /healthcheck /app/healthcheck

ENV MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true
USER 10001:10001
EXPOSE 8082
HEALTHCHECK --interval=10s --timeout=5s --start-period=60s --retries=6 \
    CMD ["java", "-cp", "/app/healthcheck", "HealthCheck", "8082", "/actuator/health/liveness"]
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=70.0", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
