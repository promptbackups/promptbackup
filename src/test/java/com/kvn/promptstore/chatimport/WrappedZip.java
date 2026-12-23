package com.kvn.promptstore.chatimport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * A made-up .zip built as one report says OpenAI writes downloads over 4 GiB (temnoon/openai_export_parser): no ZIP64,
 * the index's positions wrapped past {@code wrap} (2^32; small in quick tests), every entry's sizes after its data.
 * Filler is written as a hole, so a file of gigabytes costs the disk hardly anything.
 */
final class WrappedZip implements AutoCloseable {

    static final long FOUR_GIB = 1L << 32;

    private record Entry(String name, int method, long crc, long packed, long size, long offset) {
    }

    private final FileChannel file;
    private final long wrap;
    private final List<Entry> entries = new ArrayList<>();
    private long at;

    WrappedZip(Path path, long wrap) throws IOException {
        this.wrap = wrap;
        file = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE,
                StandardOpenOption.SPARSE);
    }

    WrappedZip stored(String name, byte[] data) throws IOException {
        return entry(name, 0, data, data);
    }

    WrappedZip deflated(String name, byte[] data) throws IOException {
        Deflater deflater = new Deflater(Deflater.DEFAULT_COMPRESSION, true);
        deflater.setInput(data);
        deflater.finish();
        ByteArrayOutputStream packed = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        while (!deflater.finished()) {
            packed.write(buffer, 0, deflater.deflate(buffer));
        }
        deflater.end();
        return entry(name, 8, data, packed.toByteArray());
    }

    /** A stored entry of {@code length} zeros, none of them written. */
    WrappedZip hole(String name, long length) throws IOException {
        CRC32 crc = new CRC32();
        byte[] zeros = new byte[1 << 20];
        for (long left = length; left > 0; left -= zeros.length) {
            crc.update(zeros, 0, (int) Math.min(left, zeros.length));
        }
        long offset = header(name, 0);
        at += length;
        return descriptor(new Entry(name, 0, crc.getValue(), length, length, offset));
    }

    private WrappedZip entry(String name, int method, byte[] data, byte[] packed) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(data);
        long offset = header(name, method);
        write(ByteBuffer.wrap(packed));
        return descriptor(new Entry(name, method, crc.getValue(), packed.length, data.length, offset));
    }

    /** The local header, its sizes left for after the data; returns where it starts. */
    private long header(String name, int method) throws IOException {
        long offset = at;
        byte[] bytes = name.getBytes(StandardCharsets.UTF_8);
        ByteBuffer b = little(30 + bytes.length);
        b.putInt(0x04034b50).putShort((short) 20).putShort((short) 0x0808).putShort((short) method).putInt(0)
                .putInt(0).putInt(0).putInt(0).putShort((short) bytes.length).putShort((short) 0).put(bytes);
        write(b.flip());
        return offset;
    }

    private WrappedZip descriptor(Entry entry) throws IOException {
        ByteBuffer b = little(16);
        b.putInt(0x08074b50).putInt((int) entry.crc()).putInt((int) entry.packed()).putInt((int) entry.size());
        write(b.flip());
        entries.add(entry);
        return this;
    }

    @Override
    public void close() throws IOException {
        long start = at;
        for (Entry e : entries) {
            byte[] bytes = e.name().getBytes(StandardCharsets.UTF_8);
            ByteBuffer b = little(46 + bytes.length);
            b.putInt(0x02014b50).putShort((short) 20).putShort((short) 20).putShort((short) 0x0808)
                    .putShort((short) e.method()).putInt(0).putInt((int) e.crc()).putInt((int) e.packed())
                    .putInt((int) e.size()).putShort((short) bytes.length).putShort((short) 0).putShort((short) 0)
                    .putShort((short) 0).putShort((short) 0).putInt(0).putInt((int) (e.offset() % wrap)).put(bytes);
            write(b.flip());
        }
        ByteBuffer end = little(22);
        end.putInt(0x06054b50).putShort((short) 0).putShort((short) 0).putShort((short) entries.size())
                .putShort((short) entries.size()).putInt((int) (at - start)).putInt((int) (start % wrap))
                .putShort((short) 0);
        write(end.flip());
        file.close();
    }

    private static ByteBuffer little(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private void write(ByteBuffer b) throws IOException {
        while (b.hasRemaining()) {
            at += file.write(b, at);
        }
    }
}
