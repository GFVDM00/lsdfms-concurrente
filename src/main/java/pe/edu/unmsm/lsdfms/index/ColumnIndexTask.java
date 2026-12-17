package pe.edu.unmsm.lsdfms.index;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.Callable;

/** Una tarea por columna, con sort externo y escritura secuencial buffered. */
final class ColumnIndexTask implements Callable<ColumnIndexTask.Statistics> {
    static final class Statistics {
        final String column;
        final long recordsRead, activeRecords, deletedRecords, fileSize;
        Statistics(String column, long read, long active, long deleted, long size) {
            this.column = column; recordsRead = read; activeRecords = active; deletedRecords = deleted; fileSize = size;
        }
    }
    private final Path snapshot, output;
    private final ColumnKeyExtractor extractor;
    private final IndexScanner.Checkpoint checkpoint;
    private final long memoryBytes;

    ColumnIndexTask(Path snapshot, Path output, ColumnKeyExtractor extractor, IndexScanner.Checkpoint checkpoint, long memoryBytes) {
        this.snapshot = snapshot; this.output = output; this.extractor = extractor;
        this.checkpoint = checkpoint; this.memoryBytes = memoryBytes;
    }
    @Override public Statistics call() throws Exception {
        boolean text = extractor.kind() == ColumnKeyExtractor.Kind.TEXT;
        ExternalIndexSort sort = new ExternalIndexSort(output.getParent(), text, memoryBytes);
        IndexScanner.Statistics scanned = IndexScanner.scan(snapshot, checkpoint,
                (offset, payload) -> sort.add(extractor.extract(payload), offset));
        Path sorted = sort.finish();
        Path keysTemp = output.resolveSibling(output.getFileName() + ".keys");
        try {
            long nextKeyPosition = IndexFileFormat.HEADER_BYTES
                    + extractor.column().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                    + scanned.activeRecords * IndexFileFormat.ENTRY_BYTES;
            try (DataOutputStream index = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(output), 64 * 1024));
                 DataOutputStream keys = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(keysTemp), 64 * 1024));
                 ExternalIndexSort.Reader reader = new ExternalIndexSort.Reader(sorted, text)) {
                IndexFileFormat.writeHeader(index, extractor.kind(), extractor.column(), scanned.activeRecords);
                while (reader.advance()) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException("INDEX cancelado");
                    ExternalIndexSort.Entry entry = reader.current;
                    if (text) {
                        index.writeLong(nextKeyPosition);
                        byte[] bytes = entry.key().bytes();
                        keys.writeShort(bytes.length); keys.write(bytes);
                        nextKeyPosition += 2L + bytes.length;
                    } else index.writeLong(entry.key().longValue());
                    index.writeLong(entry.offset());
                }
                keys.flush();
                try (InputStream input = Files.newInputStream(keysTemp)) { input.transferTo(index); }
            }
            if (Files.size(output) != nextKeyPosition) throw new IOException("Tamano del indice inconsistente");
            try (FileChannel channel = FileChannel.open(output, StandardOpenOption.WRITE)) { channel.force(true); }
            return new Statistics(extractor.column(), scanned.recordsRead, scanned.activeRecords, scanned.deletedRecords, Files.size(output));
        } finally { Files.deleteIfExists(keysTemp); Files.deleteIfExists(sorted); }
    }
}
