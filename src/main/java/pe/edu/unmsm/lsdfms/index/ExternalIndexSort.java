package pe.edu.unmsm.lsdfms.index;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Ordenamiento externo con runs acotados y fusion jerarquica de hasta 16 lectores. */
final class ExternalIndexSort {
    record Entry(IndexKey key, long offset) {}
    private static final Comparator<Entry> ORDER = Comparator.comparing(Entry::key).thenComparingLong(Entry::offset);
    private static final int FAN_IN = 16;
    private final Path directory;
    private final boolean text;
    private final long budget;
    private long estimatedBytes;
    private final List<Entry> buffer = new ArrayList<>();
    private final List<List<Path>> levels = new ArrayList<>();

    ExternalIndexSort(Path directory, boolean text, long budget) {
        this.directory = directory; this.text = text; this.budget = Math.max(1024, budget);
    }
    void add(IndexKey key, long offset) throws IOException, InterruptedException {
        long bytes = 112L + (key.isText() ? key.bytes().length : 0);
        if (!buffer.isEmpty() && estimatedBytes + bytes > budget) spill();
        buffer.add(new Entry(key, offset));
        estimatedBytes += bytes;
    }
    private void spill() throws IOException, InterruptedException {
        check();
        buffer.sort(ORDER);
        Path run = Files.createTempFile(directory, "index-run-", ".tmp");
        try (DataOutputStream output = output(run)) {
            output.writeLong(buffer.size());
            for (Entry entry : buffer) { check(); write(output, entry); }
        }
        buffer.clear(); estimatedBytes = 0;
        addRun(run, 0);
    }
    private void addRun(Path run, int level) throws IOException, InterruptedException {
        while (levels.size() <= level) levels.add(new ArrayList<>());
        List<Path> bucket = levels.get(level);
        bucket.add(run);
        if (bucket.size() == FAN_IN) {
            Path merged = merge(List.copyOf(bucket));
            bucket.clear();
            addRun(merged, level + 1);
        }
    }
    Path finish() throws IOException, InterruptedException {
        if (!buffer.isEmpty()) spill();
        List<Path> remaining = new ArrayList<>();
        for (List<Path> level : levels) remaining.addAll(level);
        if (remaining.isEmpty()) {
            Path empty = Files.createTempFile(directory, "index-empty-", ".tmp");
            try (DataOutputStream out = output(empty)) { out.writeLong(0); }
            return empty;
        }
        while (remaining.size() > 1) {
            List<Path> next = new ArrayList<>();
            for (int i = 0; i < remaining.size(); i += FAN_IN) {
                List<Path> group = remaining.subList(i, Math.min(i + FAN_IN, remaining.size()));
                next.add(group.size() == 1 ? group.get(0) : merge(group));
            }
            remaining = next;
        }
        return remaining.get(0);
    }
    private Path merge(List<Path> inputs) throws IOException, InterruptedException {
        Path merged = Files.createTempFile(directory, "index-merge-", ".tmp");
        List<Reader> readers = new ArrayList<>();
        PriorityQueue<Reader> queue = new PriorityQueue<>((a, b) -> ORDER.compare(a.current, b.current));
        try {
            long total = 0;
            for (Path input : inputs) {
                Reader reader = new Reader(input, text);
                readers.add(reader); total += reader.remaining;
                if (reader.advance()) queue.add(reader);
            }
            try (DataOutputStream out = output(merged)) {
                out.writeLong(total);
                while (!queue.isEmpty()) {
                    check();
                    Reader reader = queue.remove();
                    write(out, reader.current);
                    if (reader.advance()) queue.add(reader);
                }
            }
        } finally {
            IOException failure = null;
            for (Reader reader : readers) {
                try { reader.close(); } catch (IOException e) { if (failure == null) failure = e; else failure.addSuppressed(e); }
            }
            if (failure != null) throw failure;
        }
        for (Path input : inputs) Files.delete(input);
        return merged;
    }
    private void write(DataOutputStream out, Entry entry) throws IOException {
        if (text) { out.writeShort(entry.key.bytes().length); out.write(entry.key.bytes()); }
        else out.writeLong(entry.key.longValue());
        out.writeLong(entry.offset);
    }
    private static DataOutputStream output(Path path) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(path), 64 * 1024));
    }
    private static void check() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("INDEX cancelado");
    }
    static final class Reader implements AutoCloseable {
        final DataInputStream input;
        final boolean text;
        long remaining;
        Entry current;
        Reader(Path path, boolean text) throws IOException {
            input = new DataInputStream(new BufferedInputStream(Files.newInputStream(path), 16 * 1024));
            this.text = text;
            try { remaining = input.readLong(); }
            catch (IOException e) { input.close(); throw e; }
        }
        boolean advance() throws IOException {
            if (remaining == 0) return false;
            IndexKey key;
            if (text) {
                byte[] bytes = new byte[input.readUnsignedShort()];
                input.readFully(bytes); key = IndexKey.ofText(bytes);
            } else key = IndexKey.ofLong(input.readLong());
            current = new Entry(key, input.readLong());
            remaining--;
            return true;
        }
        @Override public void close() throws IOException { input.close(); }
    }
}
