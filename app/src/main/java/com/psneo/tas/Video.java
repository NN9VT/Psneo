package com.psneo.tas;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Quản lý hai chế độ quay. Các hàm ghi hình chỉ gọi từ luồng giả lập. */
final class Video {
    enum Mode { NONE, NORMAL, FRAMES }

    volatile Mode active = Mode.NONE; // đang quay chế độ nào
    volatile Mode kept = Mode.NONE;   // có bản tạm của chế độ nào
    volatile int liveFrames, frameCount;
    final File liveFile;
    private final File framesFile;
    private final Consumer<String> error;

    // NORMAL: mã hóa trên luồng riêng để không làm chậm game
    private ExecutorService worker;
    private volatile Mp4Writer live;
    private final AtomicInteger backlog = new AtomicInteger();
    private long audioSamples;
    private int rate;
    private double fps = 60;

    // FRAMES
    private FrameStore store;
    private final Map<Integer, Integer> marks = new HashMap<>(); // slot -> số khung lúc lưu

    Video(File cacheDir, Consumer<String> error) {
        liveFile = new File(cacheDir, "normal.mp4");
        framesFile = new File(cacheDir, "frames.bin");
        this.error = error;
    }

    void start(Mode mode, int w, int h, double coreFps, int sampleRate) throws IOException {
        discard();
        fps = coreFps;
        rate = sampleRate;
        if (mode == Mode.NORMAL) {
            live = new Mp4Writer(liveFile, w & ~1, h & ~1, (int) Math.round(fps), rate);
            worker = Executors.newSingleThreadExecutor();
            audioSamples = 0;
            liveFrames = 0;
        } else {
            store = new FrameStore(framesFile);
            marks.clear();
            frameCount = 0;
        }
        active = kept = mode;
    }

    /** NORMAL: một khung khi game đang chạy. Thời gian tính theo tiếng nên Pause không để lại khoảng trống. */
    void live(int[] argb, int w, int h, short[] pcm) {
        if (active != Mode.NORMAL) return;
        long pts = audioSamples * 1_000_000 / rate;
        audioSamples += pcm.length / 2;
        liveFrames++;
        Mp4Writer target = live;
        boolean drop = backlog.get() > 4; // máy không kịp thì bỏ hình, giữ tiếng
        backlog.incrementAndGet();
        worker.execute(() -> {
            try {
                target.audio(pcm);
                if (!drop) target.frame(argb, w, h, pts);
            } catch (Exception e) {
                error.accept("Lỗi quay video: " + e.getMessage());
            } finally {
                backlog.decrementAndGet();
            }
        });
    }

    /** FRAMES: chụp một khung thật. */
    void capture(int[] argb, int w, int h, short[] pcm) throws IOException {
        if (active != Mode.FRAMES) return;
        store.add(argb, w, h, pcm);
        frameCount = store.size();
    }

    int mark() { return active == Mode.FRAMES ? frameCount : -1; }

    void cut(int n) throws IOException {
        if (active != Mode.FRAMES || n < 0) return;
        store.truncate(n);
        frameCount = store.size();
    }

    void markSlot(int slot) {
        if (active == Mode.FRAMES) marks.put(slot, frameCount);
        else marks.remove(slot);
    }

    void loadSlot(int slot) throws IOException {
        if (active == Mode.NORMAL) {
            stop();
            error.accept("Đã dừng quay vì Load Save. Bấm Video để xem.");
        } else if (marks.containsKey(slot)) cut(marks.get(slot));
    }

    void stop() throws IOException {
        if (active == Mode.NORMAL) {
            Mp4Writer target = live;
            Future<?> done = worker.submit(target::close);
            try {
                done.get(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                kept = Mode.NONE;
                throw new IOException("Không hoàn tất được video", e);
            } finally {
                worker.shutdown();
                live = null;
                active = Mode.NONE;
            }
        }
        active = Mode.NONE;
    }

    void discard() throws IOException {
        try {
            stop();
        } finally {
            if (store != null) store.close();
            store = null;
            liveFile.delete();
            marks.clear();
            kept = Mode.NONE;
        }
    }

    /** Xuất MP4 từ bản Frames (đã dừng quay). Khung 1x là 320x240, hoặc 640x480 nếu game dùng hi-res. */
    void exportMp4(File out, int scale, IntConsumer progress) throws IOException {
        FrameStore s = store;
        int n = s.size();
        if (n == 0) throw new IOException("Chưa có khung nào");
        int base = hiRes(s, n) ? 2 : 1;
        Mp4Writer w = new Mp4Writer(out, 320 * base * scale, 240 * base * scale, (int) Math.round(fps), rate);
        try {
            long samples = 0;
            for (int i = 0; i < n; i++) {
                Pack.Shot shot = s.get(i);
                short[] pcm = s.audio(i);
                // Thời gian hình tính theo số mẫu tiếng để không lệch.
                w.frame(shot.pixels(), shot.w, shot.h, samples * 1_000_000 / rate);
                w.audio(pcm);
                samples += pcm.length / 2;
                if (i % 30 == 0) progress.accept(i * 100 / n);
            }
        } finally {
            w.close();
        }
    }

    /** GIF 30fps, tối đa 8 giây đầu, tối đa 2x. */
    void exportGif(File out, int scale, IntConsumer progress) throws IOException {
        FrameStore s = store;
        int n = s.size();
        if (n == 0) throw new IOException("Chưa có khung nào");
        scale = Math.min(2, scale);
        int gw = 320 * scale, gh = 240 * scale;
        int count = Math.min(240, (int) Math.ceil(n * 30 / fps));
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            Gif gif = new Gif(os, gw, gh);
            int[] dst = new int[gw * gh];
            for (int i = 0; i < count; i++) {
                Pack.Shot shot = s.get(Math.min(n - 1, (int) (i * fps / 30)));
                int[] src = shot.pixels();
                for (int y = 0; y < gh; y++) {
                    int row = (y * shot.h / gh) * shot.w;
                    for (int x = 0; x < gw; x++) dst[y * gw + x] = src[row + x * shot.w / gw];
                }
                gif.frame(dst, i % 3 == 0 ? 4 : 3);
                if (i % 10 == 0) progress.accept(i * 100 / count);
            }
            gif.finish();
        }
    }

    private static boolean hiRes(FrameStore s, int n) throws IOException {
        for (int i = 0; i < n; i += 30) if (s.get(i).h > 288) return true;
        return false;
    }
}
