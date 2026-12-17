package pe.edu.unmsm.lsdfms.storage;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** Offsets ordenados en disco: 8 bytes por registro, cache acotada y busqueda binaria. */
final class RecordBoundaryIndex implements AutoCloseable {
    private final Path path;
    private final RandomAccessFile file;
    private long size;
    private final Map<Long, Boolean> cache = new LinkedHashMap<>(4096, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<Long, Boolean> entry) { return size() > 4096; }
    };

    RecordBoundaryIndex(Path directory) throws IOException {
        path = Files.createTempFile(directory, ".lsdfms-offsets-", ".tmp");
        file = new RandomAccessFile(path.toFile(), "rw");
    }

    void add(long offset) throws IOException {
        file.seek(size * Long.BYTES);
        file.writeLong(offset);
        size++;
        cache.put(offset, true);
    }
    void remove(long offset) throws IOException {
        if (size == 0) return;
        file.seek((size - 1) * Long.BYTES);
        if (file.readLong() != offset) throw new IOException("Solo se puede revertir el ultimo offset");
        file.setLength(--size * Long.BYTES);
        cache.remove(offset);
    }
    boolean contains(long offset) throws IOException {
        Boolean cached = cache.get(offset);
        if (cached != null) return cached;
        long low = 0, high = size - 1;
        while (low <= high) {
            long mid = (low + high) >>> 1;
            file.seek(mid * Long.BYTES);
            long value = file.readLong();
            if (value == offset) { cache.put(offset, true); return true; }
            if (value < offset) low = mid + 1; else high = mid - 1;
        }
        cache.put(offset, false);
        return false;
    }
    long size() { return size; }
    void clear() throws IOException { file.setLength(0); size = 0; cache.clear(); }
    @Override public void close() throws IOException {
        try { file.close(); } finally { Files.deleteIfExists(path); }
    }
}
