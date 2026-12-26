# syntax=docker/dockerfile:1

FROM maven:3.9.6-eclipse-temurin-21 AS build
WORKDIR /build

COPY pom.xml ./
COPY src/main/ ./src/main/
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    mvn -B -ntp -Dmaven.test.skip=true package \
    && cp target/*.jar app.jar \
    && java -Djarmode=tools -jar app.jar extract --layers --destination extracted

FROM eclipse-temurin:21-jre-jammy AS portal
WORKDIR /app

# Uploaded files and coding activity live here. Mount a persistent volume on it:
# anything written to the container itself disappears with the next deployment.
RUN mkdir -p /app/storage
ENV STORAGE_PATH=/app/storage CODING_ANALYTICS_PATH=/app/storage/coding-analytics

# This image has no compilers, so the online compiler answers that it is unavailable.
ENV COMPILER_SANDBOX=required

# Keep application code separate so unchanged dependency layers can be reused.
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./

EXPOSE 8080
ENV PORT=8080
ENV JAVA_OPTS="-XX:+UseSerialGC -Xms128m -Xmx256m -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -Xss512k -Dfile.encoding=UTF-8 -Djava.security.egd=file:/dev/./urandom"

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]

# Optional image for sites that offer the online compiler:
#   docker build --target portal-with-compilers -t authportal-compiler ./authportal
# Student programs run only inside bubblewrap. If the host does not let bubblewrap create user
# namespaces, the portal starts normally and refuses to run programs.
FROM portal AS portal-with-compilers
RUN apt-get update \
    && apt-get install -y --no-install-recommends bubblewrap gcc libc6-dev openjdk-21-jdk-headless python3 \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --home-dir /app portal \
    && chown -R portal /app/storage
USER portal

# The plain image stays the default result of "docker build".
FROM portal
