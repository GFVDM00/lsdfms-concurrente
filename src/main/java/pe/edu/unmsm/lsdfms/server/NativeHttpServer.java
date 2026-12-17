package pe.edu.unmsm.lsdfms.server;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import pe.edu.unmsm.lsdfms.index.IndexEngine;
import pe.edu.unmsm.lsdfms.model.InsurancePolicy;
import pe.edu.unmsm.lsdfms.pack.PackEngine;
import pe.edu.unmsm.lsdfms.queue.*;
import pe.edu.unmsm.lsdfms.storage.StorageEngine;
import pe.edu.unmsm.lsdfms.storage.Metadata;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/** API nativa con admision acotada, mantenimiento indivisible y lecturas coordinadas. */
public class NativeHttpServer {
    private final int port;
    private final StorageEngine storageEngine;
    private final ThreadSafeRequestQueue requestQueue;
    private final QueueDispatcher queueDispatcher;
    private final ServerSettings settings;
    private final Semaphore admission;
    private final AtomicLong httpRequests = new AtomicLong(), httpErrors = new AtomicLong();
    private IndexEngine indexEngine;
    private HttpServer server;
    private ExecutorService threadPool;
    private volatile Metadata lastMetadata;
    private final Path activeDataPath;

    public NativeHttpServer(int port, StorageEngine storageEngine, int queueCapacity) {
        this(port, storageEngine, queueCapacity, ServerSettings.defaults());
    }
    public NativeHttpServer(int port, StorageEngine storageEngine, int queueCapacity, ServerSettings settings) {
        this.port = port; this.storageEngine = storageEngine; this.settings = settings;
        requestQueue = new ThreadSafeRequestQueue(queueCapacity);
        queueDispatcher = new QueueDispatcher(requestQueue, storageEngine);
        queueDispatcher.setPackThreads(settings.packThreads());
        admission = new Semaphore(settings.httpConcurrency());
        lastMetadata = storageEngine.getMetadata();
        activeDataPath = Path.of(lastMetadata.getActiveDataFile()).toAbsolutePath().normalize();
    }
    public void setPackEngine(PackEngine engine) { queueDispatcher.setPackEngine(engine); }
    public void setIndexEngine(IndexEngine engine) { indexEngine = engine; queueDispatcher.setIndexEngine(engine); }
    public ThreadSafeRequestQueue getRequestQueue() { return requestQueue; }

    public synchronized void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress(settings.bindAddress(), port), 128);
        threadPool = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(threadPool);
        server.createContext("/", this::handle);
        queueDispatcher.start();
        server.start();
        System.out.println("[LSDFMS] HTTP en puerto " + server.getAddress().getPort());
    }

    public synchronized void stop(int delaySeconds) {
        queueDispatcher.stop();
        boolean interrupted = false;
        for (;;) {
            try { queueDispatcher.awaitTermination(); break; }
            catch (InterruptedException e) { interrupted = true; }
        }
        if (server != null) server.stop(delaySeconds);
        if (threadPool != null) {
            threadPool.shutdown();
            try { if (!threadPool.awaitTermination(10, TimeUnit.SECONDS)) threadPool.shutdownNow(); }
            catch (InterruptedException e) { interrupted = true; threadPool.shutdownNow(); }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }

    private void handle(HttpExchange exchange) throws IOException {
        httpRequests.incrementAndGet();
        String path = exchange.getRequestURI().getPath();
        boolean health = path.equals("/api/health");
        boolean admitted = health || admission.tryAcquire();
        try {
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            if (!admitted) { unavailable(exchange, "Limite de solicitudes simultaneas"); return; }
            if (path.startsWith("/api/") && !health && !authorized(exchange)) {
                exchange.getResponseHeaders().set("WWW-Authenticate", "Bearer");
                sendJson(exchange, 401, message("Token de acceso requerido")); return;
            }
            switch (path) {
                case "/api/health" -> {
                    boolean ready = queueDispatcher.isRunning() && !requestQueue.isClosed();
                    sendJson(exchange, ready ? 200 : 503, "{\"status\":\"" + (ready ? "UP" : "STOPPING") + "\"}");
                }
                case "/api/status" -> {
                    requireMethod(exchange, "GET");
                    boolean fresh = refreshMetadata();
                    String json = SimpleJson.metadataToJson(lastMetadata, requestQueue.size());
                    sendJson(exchange, 200, json.substring(0, json.length() - 1) + ",\"snapshotOnly\":" + !fresh + "}");
                }
                case "/api/metrics" -> { requireMethod(exchange, "GET"); sendJson(exchange, 200, metrics()); }
                case "/metrics" -> { if (!authorized(exchange)) { sendJson(exchange, 401, message("Token requerido")); return; }
                    requireMethod(exchange, "GET"); sendText(exchange, 200, "text/plain; version=0.0.4", prometheus()); }
                case "/api/requests" -> requests(exchange);
                case "/api/policies" -> policies(exchange);
                case "/api/search" -> search(exchange);
                case "/api/maintenance" -> {
                    requireMethod(exchange, "POST");
                    String operation = query(exchange.getRequestURI()).getOrDefault("operation", "all");
                    RequestType type = switch (operation) {
                        case "all" -> RequestType.MAINTENANCE_ALL;
                        case "pack" -> RequestType.MAINTENANCE_PACK;
                        case "index" -> RequestType.MAINTENANCE_INDEX;
                        default -> throw new IllegalArgumentException("Operacion: all, pack o index");
                    };
                    submit(exchange, new RequestCommand<>(type, null, -1), 200);
                }
                default -> staticFile(exchange, path);
            }
        } catch (HttpError e) {
            sendJson(exchange, e.status, message(e.getMessage()));
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, message(e.getMessage()));
        } catch (Exception e) {
            System.err.println("{\"level\":\"ERROR\",\"event\":\"http_failure\",\"path\":\"" + path.replace("\"", "") + "\"}");
            sendJson(exchange, 500, message("Error interno; consulte los logs del servidor"));
        } finally {
            if (admitted && !health) admission.release();
            exchange.close();
        }
    }

    private boolean authorized(HttpExchange exchange) {
        if (settings.apiToken().isEmpty()) return true;
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        return header != null && MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8),
                ("Bearer " + settings.apiToken()).getBytes(StandardCharsets.UTF_8));
    }

    private void policies(HttpExchange exchange) throws IOException {
        try {
            switch (exchange.getRequestMethod()) {
                case "POST" -> submit(exchange, RequestCommand.ofInsert(parsePolicy(exchange)), 201);
                case "PUT" -> submit(exchange, RequestCommand.ofUpdate(offset(exchange), parsePolicy(exchange)), 200);
                case "DELETE" -> submit(exchange, RequestCommand.ofDelete(offset(exchange)), 200);
                case "GET" -> {
                    long offset = offset(exchange);
                    queueDispatcher.getDataLock().readLock().lock();
                    try {
                        InsurancePolicy policy = storageEngine.readAt(offset);
                        if (policy == null || policy.isDeleted()) sendJson(exchange, 404, message("Registro no encontrado"));
                        else sendJson(exchange, 200, SimpleJson.policyToJson(policy, offset));
                    } catch (IOException e) { sendJson(exchange, 404, message(e.getMessage())); }
                    finally { queueDispatcher.getDataLock().readLock().unlock(); }
                }
                default -> sendJson(exchange, 405, message("Metodo no permitido"));
            }
        } catch (IllegalArgumentException e) { sendJson(exchange, 400, message(e.getMessage())); }
    }

    private InsurancePolicy parsePolicy(HttpExchange exchange) throws IOException {
        byte[] body = exchange.getRequestBody().readNBytes(settings.maxBodyBytes() + 1);
        if (body.length > settings.maxBodyBytes()) throw new HttpError(413, "Cuerpo demasiado grande");
        InsurancePolicy policy = SimpleJson.parsePolicy(new String(body, StandardCharsets.UTF_8));
        if (policy.getId() < 0 || !Double.isFinite(policy.getPrima()) || policy.getPrima() < 0) {
            throw new IllegalArgumentException("Id y prima deben ser validos y no negativos");
        }
        return policy;
    }

    private static long offset(HttpExchange exchange) {
        long offset = Long.parseLong(query(exchange.getRequestURI()).getOrDefault("offset", "-1"));
        if (offset < 0) throw new IllegalArgumentException("Parametro offset no negativo requerido");
        return offset;
    }

    private void search(HttpExchange exchange) throws IOException {
        requireMethod(exchange, "GET");
        Map<String, String> query = query(exchange.getRequestURI());
        String column = query.get("column"), key = query.get("key");
        if (column == null || key == null) throw new IllegalArgumentException("column y key son obligatorios");
        queueDispatcher.getDataLock().readLock().lock();
        try {
            if (indexEngine == null || !storageEngine.getMetadata().isIndexSynced()) {
                sendJson(exchange, 409, message("Indice desactualizado: ejecute INDEX")); return;
            }
            long offset = indexEngine.searchOffset(column, column.equals("id") ? Long.parseLong(key) : key);
            if (offset < 0) { sendJson(exchange, 404, message("Registro no encontrado")); return; }
            InsurancePolicy policy = storageEngine.readAt(offset);
            if (policy == null || policy.isDeleted()) sendJson(exchange, 404, message("Registro no encontrado"));
            else sendJson(exchange, 200, SimpleJson.policyToJson(policy, offset));
        } finally { queueDispatcher.getDataLock().readLock().unlock(); }
    }

    private void submit(HttpExchange exchange, RequestCommand<?> command, int successStatus) throws IOException {
        try {
            if (!requestQueue.enqueue(command, settings.enqueueTimeoutMs(), TimeUnit.MILLISECONDS)) {
                unavailable(exchange, "Cola llena; solicitud no aceptada"); return;
            }
            exchange.getResponseHeaders().set("X-Request-Id", command.getRequestId());
            try {
                ResponseResult result = command.getFutureResponse().get(settings.responseTimeoutMs(), TimeUnit.MILLISECONDS);
                String json = SimpleJson.responseMessage(result.isSuccess(), result.getMessage(), result.getAffectedOffset());
                sendJson(exchange, result.isSuccess() ? successStatus : 400,
                        json.substring(0, json.length() - 1) + ",\"requestId\":\"" + command.getRequestId() + "\"}");
            } catch (TimeoutException e) {
                exchange.getResponseHeaders().set("Location", "/api/requests?id=" + command.getRequestId());
                sendJson(exchange, 202, requestJson(command));
            } catch (CancellationException e) { sendJson(exchange, 409, requestJson(command)); }
            catch (ExecutionException e) { sendJson(exchange, 400, message(e.getCause().getMessage())); }
        } catch (RejectedExecutionException e) { unavailable(exchange, "Servidor cerrando; solicitud no aceptada"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); sendJson(exchange, 503, message("Espera interrumpida; consulte el identificador de solicitud")); }
    }

    private void requests(HttpExchange exchange) throws IOException {
        String id = query(exchange.getRequestURI()).get("id");
        if (exchange.getRequestMethod().equals("DELETE")) {
            if (id == null) throw new IllegalArgumentException("id requerido");
            boolean cancelled = requestQueue.cancel(id);
            sendJson(exchange, cancelled ? 200 : 409, SimpleJson.responseMessage(cancelled,
                    cancelled ? "Solicitud cancelada" : "Cancelacion solo disponible mientras la solicitud sigue en cola", -1));
            return;
        }
        requireMethod(exchange, "GET");
        var requests = requestQueue.recentRequests();
        if (id != null) {
            var command = requests.stream().filter(r -> r.getRequestId().equals(id)).findFirst();
            sendJson(exchange, command.isPresent() ? 200 : 404,
                    command.map(this::requestJson).orElse(message("Solicitud no encontrada en historial reciente")));
        } else {
            sendJson(exchange, 200, "[" + String.join(",", requests.stream().map(this::requestJson).toList()) + "]");
        }
    }
    private String requestJson(RequestCommand<?> command) {
        String result = "";
        if (command.getFailureMessage() != null) result = ",\"error\":\"" + SimpleJson.escape(command.getFailureMessage()) + "\"";
        if (command.getFutureResponse().isDone() && !command.getFutureResponse().isCompletedExceptionally()) {
            ResponseResult response = command.getFutureResponse().getNow(null);
            if (response != null) result = ",\"result\":" + SimpleJson.responseMessage(response.isSuccess(), response.getMessage(), response.getAffectedOffset());
        }
        return String.format(Locale.ROOT, "{\"requestId\":\"%s\",\"type\":\"%s\",\"state\":\"%s\",\"timestamp\":%d,\"queueWaitMs\":%.3f,\"processingMs\":%.3f%s}",
                command.getRequestId(), command.getType(), command.getState(), command.getTimestamp(), command.getQueueWaitMs(), command.getProcessingMs(), result);
    }

    private String metrics() throws IOException {
        var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        var os = ManagementFactory.getOperatingSystemMXBean();
        double cpu = os instanceof com.sun.management.OperatingSystemMXBean bean ? bean.getProcessCpuLoad() : -1;
        Path data = activeDataPath.getParent();
        long free = Files.getFileStore(data).getUsableSpace();
        return String.format(Locale.ROOT, "{\"processors\":%d,\"processCpuLoad\":%.4f,\"heapUsedBytes\":%d,\"heapMaxBytes\":%d,\"diskFreeBytes\":%d,\"dataBytes\":%d,\"queueSize\":%d,\"queueCapacity\":%d,\"accepted\":%d,\"dequeued\":%d,\"rejected\":%d,\"cancelled\":%d,\"httpRequests\":%d,\"httpErrors\":%d,\"packThreads\":%d,\"indexThreads\":%d,\"indexMemoryMb\":%d,\"completed\":%d,\"failed\":%d,\"queueWaitTotalMs\":%.3f,\"processingTotalMs\":%.3f}",
                os.getAvailableProcessors(), cpu, memory.getUsed(), memory.getMax(), free, Files.size(activeDataPath), requestQueue.size(), requestQueue.capacity(),
                requestQueue.getTotalEnqueuedCount(), requestQueue.getTotalDequeuedCount(), requestQueue.getRejectedCount(), requestQueue.getCancelledCount(),
                httpRequests.get(), httpErrors.get(), settings.packThreads(), settings.indexThreads(), settings.indexMemoryMb(),
                queueDispatcher.getCompletedCount(), queueDispatcher.getFailedCount(), queueDispatcher.getWaitMillis(), queueDispatcher.getProcessingMillis());
    }
    private String prometheus() throws IOException {
        return "# TYPE lsdfms_queue_size gauge\nlsdfms_queue_size " + requestQueue.size()
                + "\n# TYPE lsdfms_requests_accepted_total counter\nlsdfms_requests_accepted_total " + requestQueue.getTotalEnqueuedCount()
                + "\n# TYPE lsdfms_requests_rejected_total counter\nlsdfms_requests_rejected_total " + requestQueue.getRejectedCount()
                + "\n# TYPE lsdfms_heap_used_bytes gauge\nlsdfms_heap_used_bytes " + ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()
                + "\n# TYPE lsdfms_data_bytes gauge\nlsdfms_data_bytes " + Files.size(activeDataPath)
                + "\n# TYPE lsdfms_operations_completed_total counter\nlsdfms_operations_completed_total " + queueDispatcher.getCompletedCount()
                + "\n# TYPE lsdfms_operations_failed_total counter\nlsdfms_operations_failed_total " + queueDispatcher.getFailedCount() + "\n";
    }

    private boolean refreshMetadata() {
        if (!queueDispatcher.getDataLock().readLock().tryLock()) return false;
        try { lastMetadata = storageEngine.getMetadata(); return true; }
        finally { queueDispatcher.getDataLock().readLock().unlock(); }
    }

    private void staticFile(HttpExchange exchange, String path) throws IOException {
        requireMethod(exchange, "GET");
        if (path.equals("/")) path = "/index.html";
        Path relative = Path.of(path.substring(1)).normalize();
        if (relative.isAbsolute() || relative.startsWith("..") || path.contains("\\") || path.indexOf('\0') >= 0) {
            sendJson(exchange, 403, message("Ruta no permitida")); return;
        }
        String resource = "/public/" + relative.toString().replace(File.separatorChar, '/');
        InputStream input = NativeHttpServer.class.getResourceAsStream(resource);
        if (input == null) {
            Path root = Path.of("src/main/resources/public").toAbsolutePath().normalize();
            Path file = root.resolve(relative).normalize();
            if (file.startsWith(root) && Files.isRegularFile(file) && file.toRealPath().startsWith(root.toRealPath())) input = Files.newInputStream(file);
        }
        if (input == null) { sendJson(exchange, 404, message("Archivo no encontrado")); return; }
        String type = path.endsWith(".html") ? "text/html; charset=UTF-8" : path.endsWith(".js") ? "application/javascript; charset=UTF-8"
                : path.endsWith(".css") ? "text/css; charset=UTF-8" : "text/plain; charset=UTF-8";
        try (InputStream content = input) { sendText(exchange, 200, type, new String(content.readAllBytes(), StandardCharsets.UTF_8)); }
    }
    private static void requireMethod(HttpExchange exchange, String method) {
        if (!exchange.getRequestMethod().equals(method)) throw new HttpError(405, "Metodo no permitido");
    }
    private void unavailable(HttpExchange exchange, String reason) throws IOException {
        exchange.getResponseHeaders().set("Retry-After", "1"); sendJson(exchange, 503, message(reason));
    }
    private static String message(String text) { return SimpleJson.responseMessage(false, text == null ? "Error" : text, -1); }
    private void sendJson(HttpExchange exchange, int status, String json) throws IOException {
        if (status >= 400) httpErrors.incrementAndGet();
        sendText(exchange, status, "application/json; charset=UTF-8", json);
    }
    private static void sendText(HttpExchange exchange, int status, String type, String text) throws IOException {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }
    private static Map<String, String> query(URI uri) {
        Map<String, String> result = new HashMap<>();
        if (uri.getRawQuery() == null) return result;
        for (String pair : uri.getRawQuery().split("&")) {
            String[] entry = pair.split("=", 2);
            result.put(URLDecoder.decode(entry[0], StandardCharsets.UTF_8), entry.length == 2 ? URLDecoder.decode(entry[1], StandardCharsets.UTF_8) : "");
        }
        return result;
    }
    private static final class HttpError extends RuntimeException {
        final int status;
        HttpError(int status, String message) { super(message); this.status = status; }
    }
}
