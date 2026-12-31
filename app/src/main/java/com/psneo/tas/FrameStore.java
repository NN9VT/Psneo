package com.psneo.tas;

import java.io.*;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.concurrent.*;

/** Timeline của chế độ quay Frames: nén song song, ghi ra file tạm, cắt lùi được. */
final class FrameStore implements Closeable {
    private final File file;
    private final RandomAccessFile out;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private final List<long[]> index = new ArrayList<>(); // offset, byte hình, w, h, số mẫu tiếng, chỗ nối
    private boolean seam; // khung kế tiếp nằm ngay sau một chỗ cắt

    private static final class Pending {
        Future<Pack.Shot> shot;
        short[] pcm;
        boolean seam;
    }

    FrameStore(File file) throws IOException {
        this.file = file;
        out = new RandomAccessFile(file, "rw");
        out.setLength(0);
    }

    synchronized void add(int[] argb, int w, int h, short[] pcm) throws IOException {
        Pending p = new Pending();
        p.shot = pool.submit(() -> Pack.Shot.of(argb, w, h));
        p.pcm = pcm;
        p.seam = seam;
        seam = false;
        pending.add(p);
        while (pending.size() > 8 || (!pending.isEmpty() && pending.peek().shot.isDone())) writeOne();
    }

    private void writeOne() throws IOException {
        try {
            Pending p = pending.remove();
            Pack.Shot s = p.shot.get();
            long at = end();
            ByteBuffer sound = ByteBuffer.allocate(p.pcm.length * 2);
            sound.asShortBuffer().put(p.pcm);
            out.seek(at);
            out.write(s.data);
            out.write(sound.array());
            index.add(new long[]{at, s.data.length, s.w, s.h, p.pcm.length, p.seam ? 1 : 0});
        } catch (InterruptedException | ExecutionException e) {
            throw new IOException(e);
        }
    }

    private long end() {
        if (index.isEmpty()) return 0;
        long[] last = index.get(index.size() - 1);
        return last[0] + last[1] + last[4] * 2;
    }

    synchronized int size() { return index.size() + pending.size(); }

    private void flush() throws IOException {
        while (!pending.isEmpty()) writeOne();
    }

    /** Bỏ mọi khung từ vị trí n, cả hình lẫn tiếng. */
    synchronized void truncate(int n) throws IOException {
        flush();
        while (index.size() > Math.max(0, n)) index.remove(index.size() - 1);
        out.setLength(end());
        seam = !index.isEmpty();
    }

    synchronized Pack.Shot get(int i) throws IOException {
        flush();
        long[] e = index.get(i);
        byte[] data = new byte[(int) e[1]];
        out.seek(e[0]);
        out.readFully(data);
        return new Pack.Shot((int) e[2], (int) e[3], data);
    }

    /** Tiếng của khung i, đã làm mờ vài mili giây hai bên chỗ nối để đỡ lụp bụp. */
    synchronized short[] audio(int i) throws IOException {
        flush();
        long[] e = index.get(i);
        byte[] data = new byte[(int) e[4] * 2];
        out.seek(e[0] + e[1]);
        out.readFully(data);
        short[] pcm = new short[(int) e[4]];
        ByteBuffer.wrap(data).asShortBuffer().get(pcm);
        boolean fadeIn = e[5] == 1;
        boolean fadeOut = i + 1 < index.size() && index.get(i + 1)[5] == 1;
        int pairs = pcm.length / 2, ramp = Math.min(128, pairs);
        for (int k = 0; k < ramp; k++)
            for (int c = 0; c < 2; c++) {
                if (fadeIn) pcm[k * 2 + c] = (short) (pcm[k * 2 + c] * k / ramp);
                if (fadeOut) pcm[(pairs - 1 - k) * 2 + c] = (short) (pcm[(pairs - 1 - k) * 2 + c] * k / ramp);
            }
        return pcm;
    }

    @Override
    public synchronized void close() throws IOException {
        pool.shutdownNow();
        pending.clear();
        out.close();
        file.delete();
    }
}
