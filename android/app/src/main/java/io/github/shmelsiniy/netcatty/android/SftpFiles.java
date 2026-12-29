package io.github.shmelsiniy.netcatty.android;

import com.jcraft.jsch.ChannelSftp;
import com.jcraft.jsch.SftpATTRS;
import com.jcraft.jsch.SftpException;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

final class SftpFiles implements RemoteFiles {
    private final ChannelSftp channel;

    SftpFiles(ChannelSftp channel) {
        this.channel = channel;
    }

    @Override public boolean shell() {
        return false;
    }

    @Override public boolean alive() {
        return !channel.isClosed() && channel.isConnected();
    }

    @Override public void close() {
        channel.disconnect();
    }

    @Override public void abort() {
        channel.disconnect();
    }

    @Override public String home() throws SftpException {
        return channel.getHome();
    }

    @Override public String directory(String path, boolean typed) throws SftpException, SftpOps.Failure {
        String found = typed ? channel.realpath(path) : path;
        SftpATTRS attrs = channel.stat(SftpPaths.escape(found));
        if (!attrs.isDir()) throw new SftpOps.Failure(SftpOps.Kind.MISSING, null);
        return found;
    }

    @Override public SftpOps.Listing list(String directory, BooleanSupplier cancelled) throws SftpException {
        return SftpOps.list(channel, directory, cancelled);
    }

    @Override public SftpEntry find(String path) throws SftpException {
        SftpATTRS attrs = SftpOps.find(channel, path);
        return attrs == null ? null : SftpOps.entry(SftpPaths.name(path), attrs);
    }

    @Override public void newFolder(String path) throws SftpException, SftpOps.Failure {
        SftpOps.newFolder(channel, path);
    }

    @Override public void rename(String from, String to) throws SftpException, SftpOps.Failure {
        SftpOps.rename(channel, from, to);
    }

    @Override public void delete(String path, BooleanSupplier cancelled, LongConsumer removed)
            throws SftpException, SftpOps.Failure {
        SftpOps.delete(channel, path, cancelled, removed);
    }

    @Override public String readlink(String path) throws SftpException {
        return channel.readlink(SftpPaths.escape(path));
    }

    @Override public void remove(String path) throws SftpException {
        try {
            channel.rm(SftpPaths.escape(path));
        } catch (SftpException gone) {
            if (gone.id != ChannelSftp.SSH_FX_NO_SUCH_FILE) throw gone;
        }
    }

    @Override public long downloadSize(String path) throws SftpException, SftpOps.Failure {
        return SftpOps.downloadable(channel, path).getSize();
    }

    @Override public long regularSize(String path) throws SftpException, SftpOps.Failure {
        SftpATTRS attrs = channel.stat(SftpPaths.escape(path));
        if (!attrs.isReg()) throw new SftpOps.Failure(SftpOps.Kind.NOT_REGULAR, SftpPaths.name(path));
        return attrs.getSize();
    }

    @Override public SftpOps.Tree scan(String path, BooleanSupplier cancelled) throws SftpException, SftpOps.Failure {
        return SftpOps.scan(channel, path, cancelled);
    }

    @Override public void upload(InputStream source, String temporary, String target, String backup, boolean replace,
                                 long declared, BooleanSupplier cancelled, BooleanSupplier commit,
                                 LongConsumer progress) throws Exception {
        SftpOps.upload(channel, source, temporary, target, backup, replace, declared, cancelled, commit, progress);
    }

    @Override public void download(String path, OutputStream destination, BooleanSupplier cancelled,
                                   LongConsumer progress) throws Exception {
        SftpOps.download(channel, path, destination, cancelled, progress);
    }
}
