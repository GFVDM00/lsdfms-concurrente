package pe.edu.unmsm.lsdfms.server;

import pe.edu.unmsm.lsdfms.storage.RafStorageEngine;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Contrapresion HTTP, seguimiento 202, autenticacion y cancelacion sin reejecucion. */
public final class ServerReliabilityTest {
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("server-reliability-");
        int port;
        try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
        CountDownLatch release = new CountDownLatch(1);
        try (RafStorageEngine storage = new RafStorageEngine(root.resolve("policies_data.dat").toFile(), root.resolve("metadata.properties").toFile())) {
            ServerSettings settings = ServerSettings.from(Map.of("LSDFMS_API_TOKEN", "test-token", "LSDFMS_RESPONSE_TIMEOUT_MS", "20",
                    "LSDFMS_ENQUEUE_TIMEOUT_MS", "10", "LSDFMS_MAX_BODY_BYTES", "1024"));
            NativeHttpServer server = new NativeHttpServer(port, storage, 1, settings);
            server.setPackEngine((s, threads) -> { release.await(10, TimeUnit.SECONDS); return 0; });
            server.start();
            try (HttpClient client = HttpClient.newHttpClient()) {
                String base = "http://localhost:" + port;
                check(send(client, base + "/api/health", "GET", null, false).statusCode() == 200, "health publico");
                check(send(client, base + "/api/status", "GET", null, false).statusCode() == 401, "API requiere token");
                check(send(client, base + "/", "GET", null, false).body().contains("LSDFMS"), "cliente web empaquetado");
                check(send(client, base + "/%2e%2e/README.md", "GET", null, false).statusCode() == 403, "path traversal bloqueado");
                check(send(client, base + "/api/policies", "POST", "not-json", true).statusCode() == 400, "JSON invalido");
                check(send(client, base + "/api/policies", "POST", "x".repeat(1025), true).statusCode() == 413, "body acotado");
                var first = send(client, base + "/api/maintenance?operation=pack", "POST", "", true);
                check(first.statusCode() == 202, "mantenimiento largo devuelve 202: " + first.body());
                check(send(client, base + "/api/status", "GET", null, true).body().contains("\"snapshotOnly\":true"), "estado responde durante mantenimiento");
                var pending = send(client, base + "/api/maintenance?operation=pack", "POST", "", true);
                check(pending.statusCode() == 202, "solicitud pendiente aceptada");
                check(send(client, base + "/api/maintenance?operation=pack", "POST", "", true).statusCode() == 503, "cola llena devuelve 503");
                String id = SimpleJson.parseFlatJson(pending.body()).get("requestId");
                check(send(client, base + "/api/requests?id=" + id, "DELETE", null, true).statusCode() == 200, "cancelacion pendiente");
                check(send(client, base + "/api/requests?id=" + id, "GET", null, true).body().contains("CANCELLED"), "estado cancelado observable");
                check(send(client, base + "/api/metrics", "GET", null, true).body().contains("\"cancelled\":1"), "metricas reales");
                release.countDown();
            } finally { release.countDown(); server.stop(0); }
        } finally {
            try (var paths = Files.walk(root)) { for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path); }
        }
        check(SimpleJson.parseFlatJson("{\"name\":\"Ana \\\"A\\\"\\n\\u00f1\"}").get("name").equals("Ana \"A\"\nñ"), "escapes JSON");
        System.out.println("ServerReliabilityTest: OK");
    }
    private static HttpResponse<String> send(HttpClient client, String url, String method, String body, boolean auth) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5));
        if (auth) builder.header("Authorization", "Bearer test-token");
        return client.send(builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    private static void check(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
