package com.kvn.promptstore.chatimport;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;

/**
 * A .zip over 4 GB written without ZIP64, as ChatGPT is reported to write its largest downloads
 * (temnoon/openai_export_parser): the index gives each entry's position less some multiple of 4 GiB, which
 * {@link java.util.zip.ZipFile} can't follow. Its sizes and its names are right, so each entry is found at the position
 * among those the index allows where a local header of its name is. Nothing outside the file is read; entries that
 * overlap (two index records pointing at one place, say) are refused; and what is read is checked against the
 * entry's length and CRC-32, so a wrong position or size never passes for a file.
 */
final class WrappedZipArchive implements ZipArchive {

    private static final int END = 22;
    private static final int MAX_COMMENT = 0xffff;
    private static final int CENTRAL = 46;
    private static final int LOCAL = 30;
    /** A larger index is no download's (100,000 entries with long names are well within it). */
    private static final int MOST_INDEX = 64 << 20;
    private static final int MOST_ENTRIES = 200_000;

    /** Where the end record says the index is, and where it really is. */
    private record Directory(long start, int size, long said) {
    }

    private record Indexed(ZipEntry entry, long said, int flags) {
    }

    private record Span(long from, long to) {
    }

    private final FileChannel file;
    private final List<ZipEntry> entries = new ArrayList<>();
    /** Where each entry's data starts. */
    private final Map<ZipEntry, Long> data = new IdentityHashMap<>();

    /** Whether the file's positions are wrapped past {@code wrap}: no ZIP64, and its index is that far off. */
    static boolean isWrapped(Path path, long wrap) throws IOException {
        try (FileChannel file = FileChannel.open(path, StandardOpenOption.READ)) {
            if (file.size() <= wrap) {
                return false;
            }
            Directory d = directory(file);
            return d != null && d.start() > d.said() && (d.start() - d.said()) % wrap == 0;
        }
    }

    /** The index by the end record; null without one, or with a ZIP64 one. */
    private static Directory directory(FileChannel file) throws IOException {
        int length = (int) Math.min(file.size(), MAX_COMMENT + END + 20);
        ByteBuffer tail = read(file, file.size() - length, length);
        for (int i = length - END; i >= 0; i--) {
            if (tail.getInt(i) != 0x06054b50) {
                continue;
            }
            if (i >= 20 && tail.getInt(i - 20) == 0x07064b50) {
                return null;
            }
            long size = tail.getInt(i + 12) & 0xffffffffL;
            long said = tail.getInt(i + 16) & 0xffffffffL;
            long start = file.size() - length + i - size;
            return start < 0 || size > MOST_INDEX ? null : new Directory(start, (int) size, said);
        }
        return null;
    }

    WrappedZipArchive(Path path, long wrap) throws IOException {
        file = FileChannel.open(path, StandardOpenOption.READ);
        boolean read = false;
        try {
            index(wrap);
            read = true;
        } finally {
            if (!read) {
                file.close();
            }
        }
    }

    private void index(long wrap) throws IOException {
        Directory directory = directory(file);
        if (directory == null) {
            throw new ZipException("no index");
        }
        ByteBuffer index = read(file, directory.start(), directory.size());
        List<Indexed> indexed = new ArrayList<>();
        for (int at = 0; at < index.limit();) {
            if (index.limit() - at < CENTRAL || index.getInt(at) != 0x02014b50 || indexed.size() >= MOST_ENTRIES) {
                throw new ZipException("the index is damaged");
            }
            int flags = index.getShort(at + 8);
            int method = index.getShort(at + 10);
            int name = index.getShort(at + 28) & 0xffff;
            int rest = (index.getShort(at + 30) & 0xffff) + (index.getShort(at + 32) & 0xffff);
            if (index.limit() - at < CENTRAL + name + rest || method != ZipEntry.STORED && method != ZipEntry.DEFLATED
                    || (flags & 1) != 0) {
                throw new ZipException("the index is damaged");
            }
            ZipEntry entry = new ZipEntry(new String(index.array(), at + CENTRAL, name, StandardCharsets.UTF_8));
            entry.setMethod(method);
            entry.setCrc(index.getInt(at + 16) & 0xffffffffL);
            entry.setCompressedSize(index.getInt(at + 20) & 0xffffffffL);
            entry.setSize(index.getInt(at + 24) & 0xffffffffL);
            indexed.add(new Indexed(entry, index.getInt(at + 42) & 0xffffffffL, flags));
            at += CENTRAL + name + rest;
        }
        List<Span> spans = new ArrayList<>(indexed.size());
        for (Indexed i : indexed) {
            spans.add(locate(i, wrap, directory.start()));
            entries.add(i.entry());
        }
        spans.sort(Comparator.comparingLong(Span::from));
        for (int i = 1; i < spans.size(); i++) {
            if (spans.get(i).from() < spans.get(i - 1).to()) {
                throw new ZipException("entries overlap");
            }
        }
    }

    /** Where the entry is: the first position the index allows that holds a local header of its name. */
    private Span locate(Indexed i, long wrap, long end) throws IOException {
        byte[] name = i.entry().getName().getBytes(StandardCharsets.UTF_8);
        for (long at = i.said(); at + LOCAL + name.length <= end; at += wrap) {
            ByteBuffer header = read(file, at, LOCAL + name.length);
            if (header.getInt(0) != 0x04034b50 || (header.getShort(26) & 0xffff) != name.length
                    || !header.slice(LOCAL, name.length).equals(ByteBuffer.wrap(name))) {
                continue;
            }
            long start = at + LOCAL + name.length + (header.getShort(28) & 0xffff);
            long to = start + i.entry().getCompressedSize();
            if (to <= end) {
                data.put(i.entry(), start);
                return new Span(at, to);
            }
        }
        throw new ZipException("an entry isn't where the index says");
    }

    private static ByteBuffer read(FileChannel file, long from, int length) throws IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        while (buffer.hasRemaining()) {
            if (file.read(buffer, from + buffer.position()) < 0) {
                throw new ZipException("cut short");
            }
        }
        return buffer.flip().order(ByteOrder.LITTLE_ENDIAN);
    }

    @Override
    public int size() {
        return entries.size();
    }

    @Override
    public Enumeration<? extends ZipEntry> entries() {
        return Collections.enumeration(entries);
    }

    @Override
    public InputStream open(ZipEntry entry) throws IOException {
        long start = data.get(entry);
        InputStream packed = new Range(start, start + entry.getCompressedSize());
        if (entry.getMethod() == ZipEntry.STORED) {
            return new Checked(packed, entry);
        }
        Inflater inflater = new Inflater(true);
        // an Inflater without a zlib header asks for one byte past the data
        InputStream padded = new SequenceInputStream(packed, new ByteArrayInputStream(new byte[1]));
        return new Checked(new InflaterInputStream(padded, inflater, 1 << 16) {
            @Override
            public void close() throws IOException {
                super.close();
                inflater.end();
            }
        }, entry);
    }

    @Override
    public void close() throws IOException {
        file.close();
    }

    /** The file's bytes from one position to another. */
    private final class Range extends InputStream {
        private long at;
        private final long to;

        Range(long from, long to) {
            this.at = from;
            this.to = to;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            if (at >= to) {
                return -1;
            }
            int n = file.read(ByteBuffer.wrap(b, off, (int) Math.min(len, to - at)), at);
            if (n < 0) {
                throw new ZipException("cut short");
            }
            at += n;
            return n;
        }
    }

    /** An entry's bytes, its length and CRC-32 checked at the end. */
    private static final class Checked extends InputStream {
        private final InputStream in;
        private final ZipEntry entry;
        private final CRC32 crc = new CRC32();
        private long count;

        Checked(InputStream in, ZipEntry entry) {
            this.in = in;
            this.entry = entry;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            int n = in.read(b, off, len);
            if (n >= 0) {
                crc.update(b, off, n);
                count += n;
            }
            if (count > entry.getSize() || n < 0 && (count != entry.getSize() || crc.getValue() != entry.getCrc())) {
                throw new ZipException("an entry's bytes aren't what the index says");
            }
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
