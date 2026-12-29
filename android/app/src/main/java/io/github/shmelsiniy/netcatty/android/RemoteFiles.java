package io.github.shmelsiniy.netcatty.android;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

interface RemoteFiles {
    final class Unavailable extends Exception {}

    boolean shell();

    boolean alive();

    void close();

    void abort();

    String home() throws Exception;

    String directory(String path, boolean typed) throws Exception;

    SftpOps.Listing list(String directory, BooleanSupplier cancelled) throws Exception;

    SftpEntry find(String path) throws Exception;

    void newFolder(String path) throws Exception;

    void rename(String from, String to) throws Exception;

    void delete(String path, BooleanSupplier cancelled, LongConsumer removed) throws Exception;

    String readlink(String path) throws Exception;

    void remove(String path) throws Exception;

    long downloadSize(String path) throws Exception;

    long regularSize(String path) throws Exception;

    SftpOps.Tree scan(String path, BooleanSupplier cancelled) throws Exception;

    void upload(InputStream source, String temporary, String target, String backup, boolean replace, long declared,
                BooleanSupplier cancelled, BooleanSupplier commit, LongConsumer progress) throws Exception;

    void download(String path, OutputStream destination, BooleanSupplier cancelled, LongConsumer progress)
            throws Exception;
}
