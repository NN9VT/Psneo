package com.psneo.tas;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Timeline của chế độ quay Frames: nén song song, ghi ra file tạm, cắt lùi được. */
final class FrameStore implements Closeable {
    private final File file;
    private final RandomAccessFile out;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final ArrayDeque<Future<Pack.Shot>> pending = new ArrayDeque<>();
    private final List<long[]> index = new ArrayList<>(); // offset, length, w, h

    FrameStore(File file) throws IOException {
        this.file = file;
        out = new RandomAccessFile(file, "rw");
        out.setLength(0);
    }

    synchronized void add(int[] argb, int w, int h) throws IOException {
        pending.add(pool.submit(() -> Pack.Shot.of(argb, w, h)));
        while (pending.size() > 8 || (!pending.isEmpty() && pending.peek().isDone())) writeOne();
    }

    private void writeOne() throws IOException {
        try {
            Pack.Shot s = pending.remove().get();
            long at = end();
            out.seek(at);
            out.write(s.data);
            index.add(new long[]{at, s.data.length, s.w, s.h});
        } catch (InterruptedException | ExecutionException e) {
            throw new IOException(e);
        }
    }

    private long end() {
        if (index.isEmpty()) return 0;
        long[] last = index.get(index.size() - 1);
        return last[0] + last[1];
    }

    synchronized int size() { return index.size() + pending.size(); }

    private void flush() throws IOException {
        while (!pending.isEmpty()) writeOne();
    }

    synchronized void truncate(int n) throws IOException {
        flush();
        while (index.size() > Math.max(0, n)) index.remove(index.size() - 1);
        out.setLength(end());
    }

    synchronized Pack.Shot get(int i) throws IOException {
        flush();
        long[] e = index.get(i);
        byte[] data = new byte[(int) e[1]];
        out.seek(e[0]);
        out.readFully(data);
        return new Pack.Shot((int) e[2], (int) e[3], data);
    }

    @Override
    public synchronized void close() throws IOException {
        pool.shutdownNow();
        pending.clear();
        out.close();
        file.delete();
    }
}
