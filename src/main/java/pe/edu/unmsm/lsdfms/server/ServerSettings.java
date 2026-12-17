package pe.edu.unmsm.lsdfms.server;

import java.nio.file.Path;
import java.util.Map;

/** Configuracion unica para ejecucion local, Docker y VM; solo JDK. */
public record ServerSettings(String bindAddress, Path dataDirectory, int queueCapacity,
                             int httpConcurrency, int packThreads, int indexThreads,
                             long indexMemoryMb, long enqueueTimeoutMs, long responseTimeoutMs,
                             int maxBodyBytes, String apiToken) {
    public ServerSettings {
        if (queueCapacity < 1 || httpConcurrency < 1 || packThreads < 1 || packThreads > 256
                || indexThreads < 0 || indexThreads > 256 || indexMemoryMb < 1
                || indexMemoryMb > 1048576 || enqueueTimeoutMs < 0 || responseTimeoutMs < 1 || maxBodyBytes < 1) {
            throw new IllegalArgumentException("Configuracion LSDFMS fuera de rango");
        }
        dataDirectory = dataDirectory.toAbsolutePath().normalize();
    }

    public static ServerSettings defaults() { return from(Map.of()); }
    public static ServerSettings from(Map<String, String> env) {
        int cpus = Runtime.getRuntime().availableProcessors();
        return new ServerSettings(env.getOrDefault("LSDFMS_BIND", "0.0.0.0"),
                Path.of(env.getOrDefault("LSDFMS_DATA_DIR", "data")),
                integer(env, "LSDFMS_QUEUE_CAPACITY", 500), integer(env, "LSDFMS_HTTP_CONCURRENCY", 128),
                integer(env, "LSDFMS_PACK_THREADS", Math.min(4, cpus)), integer(env, "LSDFMS_INDEX_THREADS", 0),
                integer(env, "LSDFMS_INDEX_MEMORY_MB", 64), integer(env, "LSDFMS_ENQUEUE_TIMEOUT_MS", 1000),
                integer(env, "LSDFMS_RESPONSE_TIMEOUT_MS", 30000), integer(env, "LSDFMS_MAX_BODY_BYTES", 1048576),
                env.getOrDefault("LSDFMS_API_TOKEN", ""));
    }
    private static int integer(Map<String, String> env, String key, int fallback) {
        return Integer.parseInt(env.getOrDefault(key, Integer.toString(fallback)));
    }
}
