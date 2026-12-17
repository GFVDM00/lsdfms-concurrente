package pe.edu.unmsm.lsdfms.benchmark;

import java.util.Locale;

/** Resultado de una configuracion de benchmark. */
public final class BenchmarkResult {

    private final String operation;
    private final long records;
    private final long activeRecords;
    private final long deletedRecords;
    private final int threads;
    private final double durationMs;
    private double speedup;
    private double efficiency;
    private double[] samples;

    public BenchmarkResult(String operation, long records, long activeRecords,
                           long deletedRecords, int threads, double durationMs) {
        this.operation = operation;
        this.records = records;
        this.activeRecords = activeRecords;
        this.deletedRecords = deletedRecords;
        this.threads = threads;
        this.durationMs = durationMs;
        this.samples = new double[]{durationMs};
    }

    public BenchmarkResult(String operation, long records, long active, long deleted, int threads, double[] samples) {
        this(operation, records, active, deleted, threads, percentile(samples, .5));
        this.samples = samples.clone();
    }
    private static double percentile(double[] values, double p) {
        if (values.length == 0) throw new IllegalArgumentException("Sin muestras");
        double[] sorted = values.clone(); java.util.Arrays.sort(sorted);
        double position = (sorted.length - 1) * p;
        int low = (int) position, high = (int) Math.ceil(position);
        return sorted[low] + (sorted[high] - sorted[low]) * (position - low);
    }
    public int getSampleCount() { return samples.length; }
    public double getMeanMs() { return java.util.Arrays.stream(samples).average().orElseThrow(); }
    public double getStddevMs() {
        if (samples.length < 2) return 0;
        double mean = getMeanMs();
        return Math.sqrt(java.util.Arrays.stream(samples).map(x -> (x - mean) * (x - mean)).sum() / (samples.length - 1));
    }
    public double getP95Ms() { return samples.length >= 100 ? percentile(samples, .95) : Double.NaN; }
    public double getP99Ms() { return samples.length >= 1000 ? percentile(samples, .99) : Double.NaN; }
    public double getThroughput() { return records * 1000.0 / durationMs; }

    public String getOperation() { return operation; }
    public long getRecords() { return records; }
    public long getActiveRecords() { return activeRecords; }
    public long getDeletedRecords() { return deletedRecords; }
    public int getThreads() { return threads; }
    public double getDurationMs() { return durationMs; }
    public double getSpeedup() { return speedup; }
    public double getEfficiency() { return efficiency; }

    void setMetrics(double speedup, double efficiency) {
        this.speedup = speedup;
        this.efficiency = efficiency;
    }

    public String toCsvRow() {
        return String.format(Locale.ROOT, "%s,%d,%d,%d,%d,%.3f,%.4f,%.4f,%d,%.3f,%.3f,%s,%s,%.3f",
                operation, records, activeRecords, deletedRecords, threads,
                durationMs, speedup, efficiency, samples.length, getMeanMs(), getStddevMs(),
                Double.isNaN(getP95Ms()) ? "" : String.format(Locale.ROOT, "%.3f", getP95Ms()),
                Double.isNaN(getP99Ms()) ? "" : String.format(Locale.ROOT, "%.3f", getP99Ms()), getThroughput());
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT,
                "%-5s hilos=%d tiempo=%.2f ms speedup=%.3f eficiencia=%.3f",
                operation, threads, durationMs, speedup, efficiency);
    }
}
