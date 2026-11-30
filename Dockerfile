FROM eclipse-temurin:21-jdk-jammy@sha256:b2711c65970c1227197c29c46e669bfdbb137524e9da0e664703a140ec25a040 AS build
WORKDIR /build
COPY --chmod=755 mvnw ./
COPY .mvn/wrapper/maven-wrapper.properties .mvn/wrapper/
COPY pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp org.apache.maven.plugins:maven-dependency-plugin:3.10.0:go-offline
COPY src/main/ src/main/
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -ntp -Dmaven.test.skip=true package \
    && cp target/ledgerflow-*.jar /build/application.jar

FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
RUN apk add --no-cache 'libexpat>=2.11.0-r0' 'zlib>=1.4-r0'
WORKDIR /app
COPY --from=build /build/application.jar /app/application.jar
USER 10001:10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60" \
    LEDGERFLOW_HEALTH_URL=http://127.0.0.1:8080/actuator/health/readiness
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=4s --start-period=45s --retries=4 \
    CMD wget -q -O /dev/null "$LEDGERFLOW_HEALTH_URL" || exit 1
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
