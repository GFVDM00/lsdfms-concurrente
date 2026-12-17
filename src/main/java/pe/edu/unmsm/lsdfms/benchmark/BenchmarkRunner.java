package pe.edu.unmsm.lsdfms.benchmark;

import pe.edu.unmsm.lsdfms.index.ParallelIndexEngine;
import pe.edu.unmsm.lsdfms.pack.ParallelPackEngine;
import pe.edu.unmsm.lsdfms.storage.Metadata;
import pe.edu.unmsm.lsdfms.storage.MetadataRepository;
import pe.edu.unmsm.lsdfms.server.SimpleJson;

import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;

/** Benchmark de extremo a extremo con muestras originales y equivalencia SHA-256. */
public final class BenchmarkRunner {
    private BenchmarkRunner() {}
    public static List<BenchmarkResult> run(BenchmarkConfig config) throws Exception {
        if (!Files.isRegularFile(config.dataFile()) || !Files.isRegularFile(config.metadataFile())) throw new IOException("Dataset o metadata inexistentes");
        Metadata metadata = new MetadataRepository(config.metadataFile().toFile()).load();
        List<String> columns = metadata.getIndexedColumns();
        if (columns == null || columns.isEmpty()) columns = List.of("id", "dni", "departamento", "tipoSeguro");
        Path output = config.csvFile();
        Files.createDirectories(output.getParent());
        String sourceHash = sha256(config.dataFile());
        writeEnvironment(config, sourceHash);
        List<BenchmarkResult> results = new ArrayList<>();
        Path reference = Files.createTempDirectory("lsdfms-reference-");
        try (BufferedWriter raw = Files.newBufferedWriter(artifact(config, ".samples.csv"), StandardCharsets.UTF_8)) {
            raw.write("operation,threads,iteration,warmup,status,duration_ms,heap_after_bytes,process_cpu_ms,snapshot_ms,partition_ms,workers_ms,merge_validate_ms,publish_ms,error\n");
            raw.flush();
            for (BenchmarkConfig.Operation operation : config.operations()) {
                Map<String, String> expected = reference(config, reference, columns, operation);
                Map<Integer, List<Double>> samples = new LinkedHashMap<>();
                config.threads().forEach(t -> samples.put(t, new ArrayList<>()));
                Random order = new Random(42);
                for (int run = 0; run < config.warmup() + config.repetitions(); run++) {
                    List<Integer> threadsOrder = new ArrayList<>(config.threads());
                    Collections.shuffle(threadsOrder, order);
                    for (int threads : threadsOrder) {
                        Path work = Files.createTempDirectory("lsdfms-bench-");
                        long started = 0, cpuStarted = 0;
                        double duration = 0;
                        Map<String, Double> stages = Map.of();
                        String status = "OK", error = "";
                        try {
                            Path source = work.resolve("dataset.dat");
                            Files.copy(config.dataFile(), source);
                            // Preparacion y validacion quedan fuera del intervalo cronometrado.
                            ParallelIndexEngine index = new ParallelIndexEngine(work, threads);
                            BenchmarkStorage storage = new BenchmarkStorage(source, config.metadataFile(), columns);
                            cpuStarted = cpuTime(); started = System.nanoTime();
                            if (operation == BenchmarkConfig.Operation.PACK) {
                                var result = new ParallelPackEngine().pack(source, work.resolve("packed.dat"), threads);
                                duration = (System.nanoTime() - started) / 1_000_000.0;
                                stages = result.getStageMillis();
                                if (result.getOriginalRecords() != metadata.getTotalRecords() || result.getActiveRecords() != metadata.getActiveRecords()
                                        || result.getDeletedRecords() != metadata.getDeletedRecords()) throw new IOException("Contadores PACK no coinciden con metadata");
                            } else {
                                index.rebuildAllIndexes(storage);
                                duration = (System.nanoTime() - started) / 1_000_000.0;
                                var result = index.getLastResult();
                                if (result.getRecordsRead() != metadata.getTotalRecords() || result.getRecordsIndexed() != metadata.getActiveRecords()
                                        || result.getRecordsDeleted() != metadata.getDeletedRecords()) throw new IOException("Contadores INDEX no coinciden con metadata");
                            }
                            for (var artifact : expected.entrySet()) {
                                if (!sha256(work.resolve(artifact.getKey())).equals(artifact.getValue())) throw new IOException("Salida distinta a referencia: " + artifact.getKey());
                            }
                            if (!sha256(source).equals(sourceHash)) throw new IOException("El origen fue modificado");
                            if (run >= config.warmup()) samples.get(threads).add(duration);
                        } catch (Exception e) {
                            status = "FAILED"; error = e.toString(); throw e;
                        } finally {
                            long heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed();
                            raw.write(String.format(Locale.ROOT, "%s,%d,%d,%s,%s,%.6f,%d,%.3f,%s,%s,%s,%s,%s,%s%n",
                                    operation, threads, run + 1, run < config.warmup(), status, duration, heap,
                                    cpuStarted == 0 ? 0 : (cpuTime() - cpuStarted) / 1_000_000.0,
                                    number(stages, "snapshot"), number(stages, "partition"), number(stages, "workers"),
                                    number(stages, "mergeAndValidate"), number(stages, "publish"), csv(error)));
                            raw.flush(); deleteTree(work);
                        }
                    }
                }
                for (var sample : samples.entrySet()) results.add(new BenchmarkResult(operation.name(), metadata.getTotalRecords(),
                        metadata.getActiveRecords(), metadata.getDeletedRecords(), sample.getKey(), sample.getValue().stream().mapToDouble(Double::doubleValue).toArray()));
            }
        } finally { deleteTree(reference); }
        SpeedupMetrics.apply(results);
        SpeedupMetrics.writeCsv(output, results);
        writeJson(config, results);
        writeChart(config, results);
        return results;
    }

    private static Map<String, String> reference(BenchmarkConfig config, Path directory, List<String> columns,
                                                  BenchmarkConfig.Operation operation) throws Exception {
        Map<String, String> hashes = new LinkedHashMap<>();
        Path source = directory.resolve("dataset.dat");
        Files.copy(config.dataFile(), source, StandardCopyOption.REPLACE_EXISTING);
        if (operation == BenchmarkConfig.Operation.PACK) {
            Path packed = directory.resolve("packed.dat");
            new SequentialPackEngine().pack(source, packed);
            hashes.put("packed.dat", sha256(packed));
        } else {
            ParallelIndexEngine engine = new ParallelIndexEngine(directory, 1);
            engine.rebuildAllIndexes(new BenchmarkStorage(source, config.metadataFile(), columns));
            for (Path index : engine.getLastResult().getOutputs()) hashes.put(index.getFileName().toString(), sha256(index));
        }
        return hashes;
    }
    private static String number(Map<String, Double> stages, String key) {
        return stages.containsKey(key) ? String.format(Locale.ROOT, "%.6f", stages.get(key)) : "";
    }
    private static String csv(String text) { return "\"" + text.replace("\"", "\"\"").replace('\n', ' ').replace('\r', ' ') + "\""; }
    private static long cpuTime() {
        var os = ManagementFactory.getOperatingSystemMXBean();
        return os instanceof com.sun.management.OperatingSystemMXBean bean ? Math.max(0, bean.getProcessCpuTime()) : 0;
    }
    private static Path artifact(BenchmarkConfig config, String extension) {
        return config.csvFile().resolveSibling(config.csvFile().getFileName() + extension);
    }
    private static String sha256(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = Files.newInputStream(path)) {
            byte[] buffer = new byte[1024 * 1024]; int n;
            while ((n = in.read(buffer)) >= 0) digest.update(buffer, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private static String quote(String text) { return "\"" + SimpleJson.escape(text) + "\""; }
    private static void writeEnvironment(BenchmarkConfig config, String hash) throws Exception {
        String commit = System.getenv().getOrDefault("LSDFMS_COMMIT", "unknown");
        try {
            Process git = new ProcessBuilder("git", "rev-parse", "HEAD").redirectErrorStream(true).start();
            if (git.waitFor(3, java.util.concurrent.TimeUnit.SECONDS) && git.exitValue() == 0) commit = new String(git.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            else git.destroyForcibly();
        } catch (IOException ignored) { /* JRE de contenedor sin git: usa LSDFMS_COMMIT. */ }
        String json = "{\"timestamp\":" + quote(java.time.Instant.now().toString()) + ",\"commit\":" + quote(commit)
                + ",\"java\":" + quote(System.getProperty("java.runtime.version")) + ",\"os\":" + quote(System.getProperty("os.name") + " " + System.getProperty("os.version"))
                + ",\"architecture\":" + quote(System.getProperty("os.arch")) + ",\"processors\":" + Runtime.getRuntime().availableProcessors()
                + ",\"heapMaxBytes\":" + Runtime.getRuntime().maxMemory() + ",\"datasetBytes\":" + Files.size(config.dataFile())
                + ",\"datasetSha256\":" + quote(hash) + ",\"dataset\":" + quote(config.dataFile().toString())
                + ",\"metadataSha256\":" + quote(sha256(config.metadataFile())) + ",\"repetitions\":" + config.repetitions()
                + ",\"warmup\":" + config.warmup() + ",\"threads\":" + config.threads() + ",\"orderSeed\":42,\"cachePolicy\":\"warm/uncontrolled; copies before timing; no OS cache eviction\",\"packBaseline\":\"same production pipeline, threads=1\",\"indexBaseline\":\"same production pipeline, threads=1\"}";
        Files.writeString(artifact(config, ".environment.json"), json);
    }
    private static void writeJson(BenchmarkConfig config, List<BenchmarkResult> results) throws IOException {
        List<String> rows = new ArrayList<>();
        for (BenchmarkResult r : results) rows.add(String.format(Locale.ROOT,
                "{\"operation\":\"%s\",\"threads\":%d,\"samples\":%d,\"medianMs\":%.6f,\"meanMs\":%.6f,\"stddevMs\":%.6f,\"speedup\":%.6f,\"efficiency\":%.6f,\"throughput\":%.6f}",
                r.getOperation(), r.getThreads(), r.getSampleCount(), r.getDurationMs(), r.getMeanMs(), r.getStddevMs(), r.getSpeedup(), r.getEfficiency(), r.getThroughput()));
        Files.writeString(artifact(config, ".json"), "[" + String.join(",", rows) + "]");
    }
    private static void writeChart(BenchmarkConfig config, List<BenchmarkResult> results) throws IOException {
        double max = Math.max(1, results.stream().mapToDouble(BenchmarkResult::getSpeedup).max().orElse(1));
        StringBuilder svg = new StringBuilder("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"800\" height=\"" + (70 + results.size() * 40) + "\"><rect width=\"100%\" height=\"100%\" fill=\"white\"/><text x=\"20\" y=\"25\" font-family=\"sans-serif\">Speedup respecto de 1 hilo (mediana)</text>");
        int y = 60;
        for (BenchmarkResult result : results) {
            svg.append(String.format(Locale.ROOT, "<text x=\"20\" y=\"%d\" font-family=\"sans-serif\">%s / %d hilos</text><rect x=\"180\" y=\"%d\" width=\"%.2f\" height=\"20\" fill=\"#176d9c\"/><text x=\"710\" y=\"%d\" font-family=\"sans-serif\">%.2fx</text>", y, result.getOperation(), result.getThreads(), y - 15, result.getSpeedup() / max * 500, y, result.getSpeedup()));
            y += 40;
        }
        Files.writeString(artifact(config, ".svg"), svg.append("</svg>").toString());
    }
    private static void deleteTree(Path directory) throws IOException {
        try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        }
    }
    public static void main(String[] args) {
        try { SpeedupMetrics.printSummary(run(BenchmarkConfig.fromArgs(args))); }
        catch (Exception e) { System.err.println("Benchmark fallido: " + e.getMessage()); System.exit(1); }
    }
}
