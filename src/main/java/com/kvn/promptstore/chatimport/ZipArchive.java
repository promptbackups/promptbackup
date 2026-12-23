package com.kvn.promptstore.chatimport;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** A .zip of a history download as the import reads it: its list of entries, and one entry's bytes at a time. */
interface ZipArchive extends Closeable {

    /** How many entries it holds. */
    int size();

    Enumeration<? extends ZipEntry> entries();

    InputStream open(ZipEntry entry) throws IOException;

    /** {@code wrap}: where positions wrap in a .zip written without ZIP64, 2^32. */
    static ZipArchive of(Path file, long wrap) throws IOException {
        if (WrappedZipArchive.isWrapped(file, wrap)) {
            return new WrappedZipArchive(file, wrap);
        }
        return of(new ZipFile(file.toFile(), StandardCharsets.UTF_8));
    }

    static ZipArchive of(ZipFile zip) {
        return new ZipArchive() {
            @Override
            public int size() {
                return zip.size();
            }

            @Override
            public Enumeration<? extends ZipEntry> entries() {
                return zip.entries();
            }

            @Override
            public InputStream open(ZipEntry entry) throws IOException {
                return zip.getInputStream(entry);
            }

            @Override
            public void close() throws IOException {
                zip.close();
            }
        };
    }
}
