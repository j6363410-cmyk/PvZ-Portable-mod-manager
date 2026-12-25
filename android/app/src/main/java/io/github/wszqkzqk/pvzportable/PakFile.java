package io.github.wszqkzqk.pvzportable;

import java.io.*;
import java.util.*;
import java.util.zip.CRC32;

/** Reader and writer for PopCap main.pak archives (every byte XORed with 0xF7). */
final class PakFile implements Closeable {
    private static final int MAGIC = 0xBAC04AC0;

    static final class Entry {
        final String name;   // as stored, backslash separated
        final int size;
        final long time;
        long offset;         // position inside the source pak
        File file;           // set when the data comes from a loose file instead

        Entry(String name, int size, long time) {
            this.name = name;
            this.size = size;
            this.time = time;
        }
    }

    /** Lower-cased, forward-slash key to entry, in archive order. */
    final LinkedHashMap<String, Entry> entries = new LinkedHashMap<>();
    private final RandomAccessFile in;

    static String key(String name) {
        return name.replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    PakFile(File file) throws IOException {
        in = new RandomAccessFile(file, "r");
        try {
            if (readIntLE() != MAGIC || readIntLE() != 0) throw new IOException("Not a main.pak archive: " + file.getName());
            List<Entry> order = new ArrayList<>();
            while (true) {
                int flags = readByte();
                if ((flags & 0x80) != 0) break;
                byte[] raw = new byte[readByte()];
                for (int i = 0; i < raw.length; i++) raw[i] = (byte) readByte();
                int size = readIntLE();
                long time = (readIntLE() & 0xffffffffL) | ((long) readIntLE() << 32);
                if (size < 0) throw new IOException("Corrupt main.pak");
                order.add(new Entry(new String(raw, "ISO-8859-1"), size, time));
            }
            long offset = in.getFilePointer();
            for (Entry e : order) {
                e.offset = offset;
                offset += e.size;
                entries.putIfAbsent(key(e.name), e);
            }
            if (offset > in.length()) throw new IOException("main.pak is truncated");
        } catch (IOException e) {
            in.close();
            throw e;
        }
    }

    private int readByte() throws IOException {
        int b = in.read();
        if (b < 0) throw new EOFException("main.pak is truncated");
        return b ^ 0xF7;
    }

    private int readIntLE() throws IOException {
        return readByte() | readByte() << 8 | readByte() << 16 | readByte() << 24;
    }

    /** Adds or replaces one entry with the contents of a loose file. */
    void put(String path, File file) throws IOException {
        if (file.length() > Integer.MAX_VALUE) throw new IOException("File too large: " + path);
        Entry old = entries.get(key(path));
        String name = old != null ? old.name : path.replace('/', '\\');
        if (name.getBytes("ISO-8859-1").length > 255) throw new IOException("Path too long: " + path);
        Entry e = new Entry(name, (int) file.length(), old != null ? old.time : 0);
        e.file = file;
        entries.put(key(path), e);
    }

    byte[] read(Entry e) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(e.size);
        copy(e, out);
        return out.toByteArray();
    }

    long crc(Entry e) throws IOException {
        CRC32 crc = new CRC32();
        copy(e, new OutputStream() {
            @Override public void write(int b) { crc.update(b); }
            @Override public void write(byte[] b, int off, int len) { crc.update(b, off, len); }
        });
        return crc.getValue();
    }

    private void copy(Entry e, OutputStream out) throws IOException {
        byte[] buf = new byte[65536];
        if (e.file != null) {
            try (InputStream is = new FileInputStream(e.file)) {
                int n;
                while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
            }
            return;
        }
        in.seek(e.offset);
        for (int left = e.size; left > 0; ) {
            int n = in.read(buf, 0, Math.min(buf.length, left));
            if (n < 0) throw new EOFException("main.pak is truncated");
            for (int i = 0; i < n; i++) buf[i] ^= (byte) 0xF7;
            out.write(buf, 0, n);
            left -= n;
        }
    }

    void write(File dest) throws IOException {
        try (OutputStream raw = new BufferedOutputStream(new FileOutputStream(dest), 65536);
             OutputStream out = new FilterOutputStream(raw) {
                 private byte[] x = new byte[65536];
                 @Override public void write(int b) throws IOException { this.out.write(b ^ 0xF7); }
                 @Override public void write(byte[] b, int off, int len) throws IOException {
                     if (x.length < len) x = new byte[len];
                     for (int i = 0; i < len; i++) x[i] = (byte) (b[off + i] ^ 0xF7);
                     this.out.write(x, 0, len);
                 }
             }) {
            writeIntLE(out, MAGIC);
            writeIntLE(out, 0);
            for (Entry e : entries.values()) {
                byte[] name = e.name.getBytes("ISO-8859-1");
                out.write(0);
                out.write(name.length);
                out.write(name, 0, name.length);
                writeIntLE(out, e.size);
                writeIntLE(out, (int) e.time);
                writeIntLE(out, (int) (e.time >>> 32));
            }
            out.write(0x80);
            for (Entry e : entries.values()) copy(e, out);
        }
    }

    private static void writeIntLE(OutputStream out, int v) throws IOException {
        for (int i = 0; i < 4; i++) out.write((v >>> (8 * i)) & 0xff);
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
