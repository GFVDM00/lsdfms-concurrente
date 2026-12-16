FROM eclipse-temurin:21-jdk-jammy AS build
WORKDIR /source
COPY src ./src
COPY scripts/build.sh ./scripts/build.sh
RUN bash scripts/build.sh

FROM eclipse-temurin:21-jre-jammy
ARG COMMIT=unknown
ENV LSDFMS_COMMIT=$COMMIT \
    LSDFMS_DATA_DIR=/app/data \
    LSDFMS_PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -Djava.io.tmpdir=/work"
WORKDIR /app
RUN groupadd --gid 10001 lsdfms && useradd --uid 10001 --gid 10001 --no-create-home lsdfms \
    && mkdir -p /app/data /app/results /work \
    && chown -R 10001:10001 /app /work
COPY --from=build --chown=10001:10001 /source/build/lsdfms.jar /app/lsdfms.jar
USER 10001:10001
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["java", "-cp", "/app/lsdfms.jar", "pe.edu.unmsm.lsdfms.server.HealthProbe"]
ENTRYPOINT ["java", "-jar", "/app/lsdfms.jar"]
