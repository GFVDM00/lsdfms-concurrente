package pe.edu.unmsm.lsdfms.storage;

import java.io.*;
import java.nio.file.*;
import java.util.zip.CRC32;

/** Undo log de una mutacion: restaurar EOF y, para DELETE/UPDATE, el flag original. */
final class MutationJournal {
    private static final int MAGIC = 0x4c534a31;
    private final Path data, journal;
    MutationJournal(Path data) {
        this.data = data;
        journal = data.resolveSibling(data.getFileName() + ".wal");
    }
    void prepare(long length, long flagOffset) throws IOException {
        if (Files.exists(journal)) throw new IOException("Existe una mutacion sin recuperar; reinicie el servidor");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeInt(MAGIC); out.writeLong(length); out.writeLong(flagOffset);
        }
        CRC32 crc = new CRC32(); crc.update(bytes.toByteArray());
        Path temporary = Files.createTempFile(data.getParent(), ".lsdfms-journal-", ".tmp");
        try {
            try (FileOutputStream file = new FileOutputStream(temporary.toFile()); DataOutputStream out = new DataOutputStream(file)) {
                out.write(bytes.toByteArray()); out.writeLong(crc.getValue()); out.flush(); file.getFD().sync();
            }
            Files.move(temporary, journal, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    void commit() throws IOException { Files.deleteIfExists(journal); }
    boolean recover() throws IOException {
        if (!Files.exists(journal)) return false;
        if (Files.size(journal) != 28) throw new IOException("Journal de longitud invalida: " + journal);
        byte[] bytes = Files.readAllBytes(journal);
        if (bytes.length != 28) throw new IOException("Journal truncado: " + journal);
        CRC32 crc = new CRC32(); crc.update(bytes, 0, 20);
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            int magic = input.readInt(); long length = input.readLong(), offset = input.readLong(), checksum = input.readLong();
            if (magic != MAGIC || checksum != crc.getValue() || length < 0 || offset < -1 || offset >= length) throw new IOException("Journal invalido: " + journal);
            try (RandomAccessFile file = new RandomAccessFile(data.toFile(), "rw")) {
                if (file.length() < length) throw new IOException("Archivo menor que el EOF del journal");
                file.setLength(length);
                if (offset >= 0) { file.seek(offset); file.writeByte(0); }
                file.getFD().sync();
            }
        }
        commit();
        return true;
    }
}
