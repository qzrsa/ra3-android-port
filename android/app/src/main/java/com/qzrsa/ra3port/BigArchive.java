package com.qzrsa.ra3port;

import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/** Reader for EA BIG4/BIGF archives as shipped with Red Alert 3. */
public class BigArchive implements Closeable {
    public static final class Entry {
        public final String name;
        public final long offset;
        public final long size;

        Entry(String name, long offset, long size) {
            this.name = name;
            this.offset = offset;
            this.size = size;
        }
    }

    private final RandomAccessFile fp;
    public final String magic;
    public final long archiveSize;
    public final int indexSize;
    public final List<Entry> entries = new ArrayList<>();

    public BigArchive(File file) throws IOException {
        fp = new RandomAccessFile(file, "r");
        byte[] header = new byte[16];
        fp.readFully(header);
        magic = new String(header, 0, 4, "US-ASCII");
        if (!"BIG4".equals(magic) && !"BIGF".equals(magic)) {
            fp.close();
            throw new IOException("not a BIG archive: " + file.getName());
        }
        archiveSize = le32(header, 4);
        long count = be32(header, 8);
        long index = be32(header, 12);
        if (count < 0 || count > 1_000_000 || index < 16 || index > 256L * 1024 * 1024
                || archiveSize != file.length()) {
            fp.close();
            throw new IOException("implausible BIG header: " + file.getName());
        }
        indexSize = (int) index;
        byte[] data = new byte[indexSize];
        fp.readFully(data);
        int pos = 0;
        for (long i = 0; i < count; i++) {
            if (pos + 8 > data.length) {
                fp.close();
                throw new IOException("truncated entry table");
            }
            long offset = be32(data, pos);
            long size = be32(data, pos + 4);
            pos += 8;
            int end = pos;
            while (end < data.length && data[end] != 0) end++;
            if (end >= data.length) {
                fp.close();
                throw new IOException("unterminated entry name");
            }
            String name = new String(data, pos, end - pos, "US-ASCII");
            pos = end + 1;
            if (offset < 16 || offset + size > archiveSize) {
                fp.close();
                throw new IOException("entry outside archive: " + name);
            }
            entries.add(new Entry(name, offset, size));
        }
    }

    private static long be32(byte[] b, int p) {
        return ((long) (b[p] & 0xff) << 24) | ((b[p + 1] & 0xff) << 16)
                | ((b[p + 2] & 0xff) << 8) | (b[p + 3] & 0xff);
    }

    private static long le32(byte[] b, int p) {
        return (b[p] & 0xffL) | ((b[p + 1] & 0xffL) << 8)
                | ((b[p + 2] & 0xffL) << 16) | ((b[p + 3] & 0xffL) << 24);
    }

    /** Extract raw stored bytes; game-specific compression is not decoded. */
    public File extract(Entry entry, File outputDir) throws IOException {
        String safe = entry.name.replace('\\', '/');
        while (safe.startsWith("/")) safe = safe.substring(1);
        String[] parts = safe.split("/");
        File target = outputDir;
        for (String part : parts) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) continue;
            target = new File(target, part);
        }
        if (target.equals(outputDir)) throw new IOException("unsafe entry name");
        File parent = target.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("cannot create " + parent);
        }
        fp.seek(entry.offset);
        byte[] buffer = new byte[64 * 1024];
        long remaining = entry.size;
        try (FileOutputStream out = new FileOutputStream(target)) {
            while (remaining > 0) {
                int n = fp.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                if (n <= 0) throw new IOException("unexpected EOF");
                out.write(buffer, 0, n);
                remaining -= n;
            }
        }
        return target;
    }

    /** Read raw stored bytes of one entry (for cross-layer CRC checks). */
    public byte[] read(Entry entry) throws IOException {
        fp.seek(entry.offset);
        byte[] out = new byte[(int) entry.size];
        fp.readFully(out);
        return out;
    }

    @Override
    public void close() throws IOException {
        fp.close();
    }
}
