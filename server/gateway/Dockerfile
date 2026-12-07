# Builds the gateway service image. Run from the repository root:
#   docker build -f server/gateway/Dockerfile server
# The jar is platform-independent, so it compiles natively when the image targets another architecture.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk@sha256:83f4a7fc27df94dcc7b8de04d14cbbba8da14406f921e966969c3b09000aa507 AS build
WORKDIR /src
COPY . .
ARG VERSION=0.0.1-SNAPSHOT
# MAVEN_MIRROR replaces Maven Central (dependencies and the Maven distribution) when it is unreachable.
ARG MAVEN_MIRROR=
RUN --mount=type=cache,target=/root/.m2,sharing=locked \
    if [ -n "$MAVEN_MIRROR" ]; then \
      export MVNW_REPOURL="${MAVEN_MIRROR%/}"; \
      printf '<settings><mirrors><mirror><id>mirror</id><mirrorOf>*</mirrorOf><url>%s</url></mirror></mirrors></settings>' "$MAVEN_MIRROR" > /tmp/settings.xml; \
      set -- -s /tmp/settings.xml; \
    fi \
    && ./mvnw -B -ntp "$@" -pl gateway -am package -DskipTests -Drevision="$VERSION" \
    && cp "gateway/target/gateway-$VERSION.jar" /app.jar \
    && java -Djarmode=tools -jar /app.jar extract --layers --destination /layers

FROM eclipse-temurin:25-jre@sha256:ecdc0adb37bde1a281c4d245a3cd535004b1fc8322d560f5b09463b248c81df0
ARG VERSION=0.0.1-SNAPSHOT
LABEL org.opencontainers.image.title="duofolk-gateway" org.opencontainers.image.version=$VERSION
RUN groupadd --gid 10001 duofolk && useradd --uid 10001 --gid 10001 --no-create-home duofolk
WORKDIR /app
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
ENV TZ=UTC SPRING_PROFILES_ACTIVE=prod SERVER_PORT=8080 MANAGEMENT_PORT=18080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError -Duser.timezone=UTC"
EXPOSE 8080
USER 10001:10001
# The JRE image has no HTTP client; bash asks the readiness probe on the management port.
HEALTHCHECK --interval=10s --timeout=3s --start-period=20s --retries=30 CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${MANAGEMENT_PORT} && printf 'GET /actuator/health/readiness HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && read -r status <&3 && [[ $status == *' 200 '* ]]"]
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
