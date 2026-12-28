package io.github.shmelsiniy.netcatty.android;

final class OutputRing {
    private static final int LINE_SEARCH = 4096;
    private final int limit;
    private byte[] buffer = new byte[0];
    private int start;
    private int size;
    private boolean dropped;

    OutputRing(int limit) {
        this.limit = limit;
    }

    synchronized void add(byte[] data) {
        int length = data.length;
        int offset = 0;
        if (length > limit) {
            offset = length - limit;
            length = limit;
            dropped = true;
            start = 0;
            size = 0;
        }
        if (size + length > buffer.length) grow(Math.min(limit, Math.max(size + length, buffer.length * 2 + 4096)));
        int excess = size + length - buffer.length;
        if (excess > 0) {
            start = (start + excess) % buffer.length;
            size -= excess;
            dropped = true;
        }
        if (length == 0) return;
        int end = (start + size) % buffer.length;
        int first = Math.min(length, buffer.length - end);
        System.arraycopy(data, offset, buffer, end, first);
        System.arraycopy(data, offset + first, buffer, 0, length - first);
        size += length;
    }

    private void grow(int capacity) {
        if (capacity <= buffer.length) return;
        byte[] next = new byte[capacity];
        copy(0, next, size);
        buffer = next;
        start = 0;
    }

    private void copy(int from, byte[] target, int length) {
        if (length == 0) return;
        int position = (start + from) % buffer.length;
        int first = Math.min(length, buffer.length - position);
        System.arraycopy(buffer, position, target, 0, first);
        System.arraycopy(buffer, 0, target, first, length - first);
    }

    synchronized byte[] snapshot() {
        int from = 0;
        if (dropped) {
            for (int i = 0; i < Math.min(size, LINE_SEARCH); i++) {
                if (buffer[(start + i) % buffer.length] == '\n') {
                    from = i + 1;
                    break;
                }
            }
        }
        byte[] result = new byte[size - from];
        copy(from, result, result.length);
        return result;
    }

    synchronized byte[] drain() {
        byte[] result = snapshot();
        clear();
        return result;
    }

    synchronized void clear() {
        start = 0;
        size = 0;
        dropped = false;
    }
}
