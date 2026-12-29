package io.github.shmelsiniy.netcatty.android;

final class SftpEntry {
    final String name;
    final boolean directory;
    final boolean link;
    final long size;
    final long modified;
    final int permissions;
    final int owner;
    final int group;

    SftpEntry(String name, boolean directory, boolean link, long size, long modified, int permissions,
              int owner, int group) {
        this.name = name;
        this.directory = directory;
        this.link = link;
        this.size = size;
        this.modified = modified;
        this.permissions = permissions;
        this.owner = owner;
        this.group = group;
    }
}
