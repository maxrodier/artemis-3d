package ca.artemis.game.assets;

import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Read-only Gothic 3 G3V0 pack archive.
 *
 * The table format is the original 2006 G3V0 layout: a 48-byte header, raw file
 * payloads, then a recursive directory/file table. Payload bytes are returned
 * unchanged except for zlib decompression when the entry itself declares zlib
 * compression. No image, mesh or archive payload is re-encoded.
 */
public final class G3Pak implements Closeable {

    private static final int SIGNATURE = 0x30563347; // "G3V0" little-endian
    private static final int FILE_ATTRIBUTE_DIRECTORY = 0x10;
    private static final int COMPRESSION_NONE = 0;
    private static final int COMPRESSION_ZLIB = 2;

    private final Path path;
    private final FileChannel channel;
    private final List<Entry> entries;
    private final Map<String, Entry> byName;

    public static final class Entry {
        private final String name;
        private final long offset;
        private final long compressedSize;
        private final long size;
        private final int compression;
        private final int attributes;
        private final String comment;

        private Entry(String name, long offset, long compressedSize, long size, int compression, int attributes, String comment) {
            this.name = name;
            this.offset = offset;
            this.compressedSize = compressedSize;
            this.size = size;
            this.compression = compression;
            this.attributes = attributes;
            this.comment = comment;
        }

        public String name() { return name; }
        public long offset() { return offset; }
        public long compressedSize() { return compressedSize; }
        public long size() { return size; }
        public int compression() { return compression; }
        public int attributes() { return attributes; }
        public String comment() { return comment; }
        public boolean compressed() { return compression == COMPRESSION_ZLIB; }

        @Override public String toString() {
            return name + " (" + size + " bytes" + (compressed() ? ", zlib" : "") + ")";
        }
    }

    private G3Pak(Path path, FileChannel channel, List<Entry> entries) {
        this.path = path;
        this.channel = channel;
        this.entries = Collections.unmodifiableList(entries);
        Map<String, Entry> map = new LinkedHashMap<>();
        for (Entry entry : entries) {
            map.putIfAbsent(normalize(entry.name()), entry);
        }
        this.byName = Collections.unmodifiableMap(map);
    }

    public static G3Pak open(Path path) throws IOException {
        FileChannel channel = FileChannel.open(path);
        boolean success = false;
        try {
            long fileSize = channel.size();
            ByteBuffer header = readExactly(channel, 0, Math.min(48, fileSize));
            header.order(ByteOrder.LITTLE_ENDIAN);
            if (header.remaining() < 48 || header.getInt(4) != SIGNATURE) {
                throw new IOException(path + " is not a Gothic 3 G3V0 archive");
            }
            long tableOffset = header.getLong(32);
            long tableEnd = header.getLong(40);
            if (tableOffset < 48 || tableOffset >= fileSize || tableEnd <= tableOffset || tableEnd > fileSize) {
                throw new IOException(path + " has an invalid G3V0 file table range");
            }
            long tableLength = tableEnd - tableOffset;
            if (tableLength > Integer.MAX_VALUE - 8) {
                throw new IOException(path + " file table is too large");
            }
            ByteBuffer table = readExactly(channel, tableOffset, tableLength);
            table.order(ByteOrder.LITTLE_ENDIAN);
            List<Entry> out = new ArrayList<>();
            parseEntry(path, table, out);
            G3Pak pak = new G3Pak(path, channel, out);
            success = true;
            return pak;
        } finally {
            if (!success) channel.close();
        }
    }

    private static void parseEntry(Path archive, ByteBuffer table, List<Entry> out) throws IOException {
        require(table, 36, archive + ": truncated table entry header");
        int headerStart = table.position();
        table.position(headerStart + 32);
        int attributes = table.getInt();
        if ((attributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
            readString(table, archive); // directory path; file entries already carry full relative paths
            int directoryCount = readCount(table, archive, "directory");
            for (int i = 0; i < directoryCount; i++) parseEntry(archive, table, out);
            int fileCount = readCount(table, archive, "file");
            for (int i = 0; i < fileCount; i++) parseEntry(archive, table, out);
            return;
        }

        require(table, 32, archive + ": truncated file entry");
        long offset = table.getLong();
        long compressedSize = table.getLong();
        long size = table.getLong();
        table.getInt(); // unknown, zero in the original archives
        int compression = table.getInt();
        String name = readString(table, archive);
        String comment = readString(table, archive);
        if (name.isEmpty()) throw new IOException(archive + ": file table entry without a name");
        if (compression != COMPRESSION_NONE && compression != COMPRESSION_ZLIB) {
            throw new IOException(archive + ": unsupported compression " + compression + " for " + name);
        }
        if (offset < 0 || compressedSize < 0 || size < 0 || compressedSize > Integer.MAX_VALUE || size > Integer.MAX_VALUE) {
            throw new IOException(archive + ": invalid payload sizes for " + name);
        }
        out.add(new Entry(name, offset, compressedSize, size, compression, attributes, comment));
    }

    private static int readCount(ByteBuffer table, Path archive, String kind) throws IOException {
        require(table, 4, archive + ": truncated " + kind + " count");
        int count = table.getInt();
        if (count < 0) throw new IOException(archive + ": negative " + kind + " count");
        return count;
    }

    private static String readString(ByteBuffer table, Path archive) throws IOException {
        require(table, 4, archive + ": truncated string length");
        int length = table.getInt();
        if (length < 0 || length > 1024 * 1024) throw new IOException(archive + ": invalid table string length " + length);
        if (length == 0) return "";
        require(table, length + 1, archive + ": truncated string");
        byte[] bytes = new byte[length];
        table.get(bytes);
        byte terminator = table.get();
        if (terminator != 0) throw new IOException(archive + ": unterminated table string");
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }

    private static void require(ByteBuffer buffer, int bytes, String message) throws IOException {
        if (buffer.remaining() < bytes) throw new EOFException(message);
    }

    private static ByteBuffer readExactly(FileChannel channel, long position, long length) throws IOException {
        if (length > Integer.MAX_VALUE) throw new IOException("read is too large");
        ByteBuffer buffer = ByteBuffer.allocate((int) length);
        while (buffer.hasRemaining()) {
            int read = channel.read(buffer, position + buffer.position());
            if (read < 0) throw new EOFException("unexpected end of archive");
            if (read == 0) Thread.yield();
        }
        buffer.flip();
        return buffer;
    }

    public byte[] read(Entry entry) throws IOException {
        if (entry == null) throw new IllegalArgumentException("entry == null");
        ByteBuffer rawBuffer = readExactly(channel, entry.offset(), entry.compressedSize());
        byte[] raw = rawBuffer.array();
        if (entry.compression() == COMPRESSION_NONE) {
            if (entry.compressedSize() != entry.size()) {
                throw new IOException(path + ": uncompressed size mismatch for " + entry.name());
            }
            return raw;
        }

        byte[] result = new byte[(int) entry.size()];
        Inflater inflater = new Inflater();
        inflater.setInput(raw);
        try {
            int written = inflater.inflate(result);
            if (written != entry.size() || !inflater.finished()) {
                throw new IOException(path + ": zlib payload for " + entry.name() + " decoded to " + written + " of " + entry.size() + " bytes");
            }
            return result;
        } catch (DataFormatException e) {
            throw new IOException(path + ": invalid zlib payload for " + entry.name(), e);
        } finally {
            inflater.end();
        }
    }

    public byte[] read(String name) throws IOException {
        Entry entry = entry(name);
        if (entry == null) throw new IOException(path + ": missing " + name);
        return read(entry);
    }

    public Entry entry(String name) {
        return byName.get(normalize(name));
    }

    public List<Entry> entries() {
        return entries;
    }

    public Path path() {
        return path;
    }

    public int size() {
        return entries.size();
    }

    public static String normalize(String name) {
        return name.replace('\\', '/').replaceFirst("^/+", "").toLowerCase(Locale.ROOT);
    }

    @Override public void close() throws IOException {
        channel.close();
    }
}
