package com.psneo.tas;

import android.graphics.Bitmap;
import android.media.*;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Choreographer;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Luồng giả lập: chỉ luồng này được gọi vào core, TasEngine và phần ghi hình. */
final class Emulator extends Thread {
    interface Task { void run() throws Exception; }

    final Bitmap screen = Bitmap.createBitmap(1408, 1152, Bitmap.Config.ARGB_8888);
    /** Bản đã qua bộ lọc, chỉ dùng để vẽ. Ảnh save và video lấy từ screen. */
    final Bitmap view = Bitmap.createBitmap(1408, 1152, Bitmap.Config.ARGB_8888);
    volatile int viewW, viewH; // 0 = không lọc, vẽ thẳng screen
    volatile boolean deinterlace, scale2x, highRes;
    private int scale = 1; // độ phân giải của game đang chạy
    final TasEngine engine = new TasEngine(new TasEngine.Core() {
        public void run(int input) {
            Native.run(input);
            List<int[][]> codes = cheats;
            if (!codes.isEmpty() && ram != null) Cheats.apply(codes, ram);
            refresh();
        }
        public byte[] save() { return Native.save(); }
        public boolean restore(byte[] s) { return Native.restore(s); }
        public void reset() { Native.reset(); }
        public Pack.Shot shot() { return Pack.Shot.of(pixels(), Math.max(1, videoW), Math.max(1, videoH)); }
        public void show(Pack.Shot s) {
            try {
                int[] px = s.pixels();
                synchronized (screen) {
                    screen.setPixels(px, 0, s.w, 0, 0, s.w, s.h);
                    videoW = s.w;
                    videoH = s.h;
                }
                Native.setVideo(px, s.w, s.h);
                filter();
                onChange.run();
            } catch (IOException e) {
                fail(e);
            }
        }
    });
    final Video video;
    volatile int videoW, videoH, measured, liveInput;
    volatile boolean running, sound = true;
    volatile boolean fast;
    volatile int fastFactor; // 0 = nhanh hết mức
    volatile List<int[][]> cheats = List.of(); // các cheat đang bật
    private ByteBuffer ram;
    volatile String game;
    Runnable onChange = () -> {};
    Consumer<File> onLoaded = f -> {};
    private final Consumer<String> error;
    private final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    private AudioTrack track;
    private int written, target, synced;
    private final Resampler resampler = new Resampler();
    volatile float refreshHz = 60;
    private volatile double fps = 60;
    private int rate = 44100;

    Emulator(File cacheDir, Consumer<String> error) {
        super("emulator");
        this.error = error;
        video = new Video(cacheDir, error);
    }

    /** Chạy một việc trên luồng giả lập, chỉ khi đã nạp game. */
    void post(Task t) {
        queue.add(() -> {
            if (game == null) return;
            try { t.run(); } catch (Exception | OutOfMemoryError ex) { fail(ex); }
            onChange.run();
        });
    }

    /** Dùng cho việc không cần game (dừng quay, xóa bản tạm). */
    void always(Task t) {
        queue.add(() -> {
            try { t.run(); } catch (Exception | OutOfMemoryError ex) { fail(ex); }
            onChange.run();
        });
    }

    void load(String core, File file, String systemDir, File thumbnail) {
        queue.add(() -> {
            unload();
            try {
                scale = highRes ? 2 : 1;
                Native.setScale(scale);
                if (!Native.load(core, file.getPath(), systemDir)) {
                    error.accept("Không mở được game. Kiểm tra file .cue/.bin và BIOS.");
                } else {
                    fps = Native.fps();
                    rate = Native.sampleRate();
                    openAudio();
                    ram = Native.ram();
                    game = file.getName().replaceFirst("\\.[^.]+$", "");
                    running = true;
                    thumb = thumbnail;
                    onLoaded.accept(file);
                }
            } catch (Exception | OutOfMemoryError ex) {
                fail(ex);
            }
            onChange.run();
        });
    }

    private File thumb;

    /** Ảnh nhỏ cho thư viện game. */
    void snapshot() {
        if (game == null || thumb == null || videoW == 0) return;
        Bitmap full = Bitmap.createBitmap(pixels(), videoW, videoH, Bitmap.Config.ARGB_8888);
        try (OutputStream os = new FileOutputStream(thumb)) {
            Bitmap.createScaledBitmap(full, 168, 126, true).compress(Bitmap.CompressFormat.PNG, 100, os);
        } catch (IOException e) {
            thumb.delete();
        }
    }

    private void unload() {
        snapshot();
        running = false;
        game = null;
        videoW = videoH = viewW = viewH = 0;
        engine.forget();
        fast = false;
        ram = null;
        cheats = List.of();
        try { video.stop(); } catch (IOException e) { fail(e); }
        Native.unload();
    }

    void exit() {
        queue.add(() -> {
            unload();
            onChange.run();
        });
    }

    void togglePause() {
        post(() -> {
            if (!running) engine.clearHistory();
            else fast = false;
            running = !running;
        });
    }

    void stepForward() {
        post(() -> {
            if (running || video.active == Video.Mode.NORMAL) return;
            if (engine.step(liveInput, true, video.mark())) capture(Native.audio());
            else error.accept("Đã phát hết");
        });
    }

    void stepBack() {
        post(() -> {
            if (running || video.active == Video.Mode.NORMAL) return;
            int mark = engine.back();
            if (mark >= 0) video.cut(mark);
        });
    }

    void reset() { post(engine::reset); }

    void startRec(boolean on) {
        post(() -> {
            if (on) engine.startRec();
            else engine.stopRec();
        });
    }

    void replay() {
        post(() -> {
            if (engine.replay()) running = true;
        });
    }

    void save(int slot, File target) {
        post(() -> {
            File tmp = new File(target.getPath() + ".tmp");
            try (OutputStream os = new FileOutputStream(tmp)) { engine.save(os); }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            video.markSlot(slot);
            error.accept("Đã lưu slot " + slot + (video.mark() >= 0 ? " · mốc F" + video.mark() : ""));
        });
    }

    void loadSlot(int slot, File source) {
        post(() -> {
            try (InputStream is = new FileInputStream(source)) { engine.load(is); }
            video.loadSlot(slot);
            fast = false;
        });
    }

    void startVideo(Video.Mode mode) {
        post(() -> {
            if (videoW == 0) throw new IOException("Chưa có hình");
            // Normal luôn quay ở độ phân giải gốc cho nhẹ.
            video.start(mode, videoW / scale, videoH / scale, fps, rate);
            if (mode == Video.Mode.NORMAL) { // quay Normal thì game chạy bình thường, không Pause / tua
                engine.clearHistory();
                fast = false;
                running = true;
            }
        });
    }

    private int[] pixels() {
        int w = Math.max(1, videoW), h = Math.max(1, videoH);
        int[] px = new int[w * h];
        screen.getPixels(px, 0, w, 0, 0, w, h);
        return px;
    }

    private Bitmap recording;

    /** Hình đưa vào video: theo mục Khử sọc trong menu CRT (Scale2x thì không áp dụng). */
    private int[] recordPixels() {
        if (!deinterlace) return pixels();
        if (recording == null) recording = Bitmap.createBitmap(1408, 1152, Bitmap.Config.ARGB_8888);
        int size = Native.filtered(recording, true, false);
        int w = size >> 16, h = size & 0xFFFF;
        if (w != videoW || h != videoH) return pixels();
        int[] px = new int[w * h];
        recording.getPixels(px, 0, w, 0, 0, w, h);
        return px;
    }

    private void capture(short[] pcm) throws IOException {
        if (video.active == Video.Mode.FRAMES && videoW > 0) video.capture(recordPixels(), videoW, videoH, pcm);
    }

    private void refresh() {
        synchronized (screen) {
            int size = Native.video(screen);
            if (size != 0) { videoW = size >> 16; videoH = size & 0xFFFF; }
            filter();
        }
        onChange.run();
    }

    private void filter() {
        int size = deinterlace || scale2x ? Native.filtered(view, deinterlace, scale2x) : 0;
        viewW = size >> 16;
        viewH = size & 0xFFFF;
    }

    /** Vẽ lại sau khi đổi bộ lọc lúc đang Pause. */
    void refilter() {
        post(() -> {
            synchronized (screen) { filter(); }
        });
    }

    private void fail(Throwable ex) {
        running = false;
        error.accept("Lỗi: " + ex.getMessage());
    }

    private void openAudio() {
        if (track != null) track.release();
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        target = Math.max(min / 4, rate * 6 / 100); // giữ sẵn khoảng 60 ms tiếng
        track = new AudioTrack.Builder()
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(target * 2 * 4).build();
        if (Build.VERSION.SDK_INT >= 31) track.setStartThresholdInFrames(target / 2);
        written = 0;
        track.play();
    }

    private void writeAudio(short[] pcm) {
        int queued = written - track.getPlaybackHeadPosition();
        if (queued < target / 4) { // vừa Pause / tua / tắt tiếng xong: lót im lặng cho đầy lại
            short[] silence = new short[Math.max(0, target - queued) * 2];
            int put = track.write(silence, 0, silence.length, AudioTrack.WRITE_NON_BLOCKING);
            written += Math.max(0, put) / 2;
            queued = target;
        }
        // Màn hình nhanh / chậm hơn game chút thì co tiếng theo, và chỉnh thêm tối đa 0.5% để bộ đệm quanh mức giữ sẵn.
        double base = synced > 0 ? refreshHz / synced / fps : 1;
        double fill = Math.max(-1, Math.min(1, (queued - target) / (double) target));
        short[] out = resampler.process(pcm, base * (1 + 0.005 * fill));
        int put = track.write(out, 0, out.length, AudioTrack.WRITE_NON_BLOCKING);
        written += Math.max(0, put) / 2;
    }

    // ---------- Nhịp quét màn hình ----------

    private final Runnable tick = () -> { };
    private final AtomicBoolean ticking = new AtomicBoolean(), tickPending = new AtomicBoolean();
    private Handler vsync;

    private final Choreographer.FrameCallback onVsync = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long time) {
            if (!Emulator.this.running || fast) {
                ticking.set(false);
                return;
            }
            if (tickPending.compareAndSet(false, true)) queue.add(tick);
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void startTicks() {
        if (vsync == null) {
            HandlerThread t = new HandlerThread("vsync", android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
            t.start();
            vsync = new Handler(t.getLooper());
        }
        if (ticking.compareAndSet(false, true))
            vsync.post(() -> Choreographer.getInstance().postFrameCallback(onVsync));
    }

    private long mark = System.nanoTime();
    private int count;

    private void frame() throws Exception {
        if (!engine.step(liveInput, false, -1)) {
            running = false;
            error.accept("Đã phát hết");
            onChange.run();
            return;
        }
        short[] pcm = Native.audio();
        if (sound && !fast) writeAudio(pcm);
        capture(pcm);
        if (video.active == Video.Mode.NORMAL && videoW > 0) video.live(recordPixels(), videoW, videoH, pcm);
        count++;
        long now = System.nanoTime();
        if (now - mark >= 1_000_000_000L) {
            measured = (int) Math.round(count * 1e9 / (now - mark));
            mark = now;
            count = 0;
        }
    }

    @Override
    public void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        long next = System.nanoTime();
        int ticks = 0;
        while (true) {
            try {
                boolean active = running && game != null;
                // > 0: chạy theo nhịp quét màn hình. 0: canh bằng đồng hồ (tua nhanh, hoặc màn không khớp).
                synced = active && !fast ? Resampler.divider(refreshHz, fps) : 0;
                Runnable r;
                if (!active) r = queue.take();
                else if (synced > 0) {
                    startTicks();
                    r = queue.poll(100, TimeUnit.MILLISECONDS);
                    if (r == null) continue;
                } else r = queue.poll();
                if (r == tick) {
                    tickPending.set(false);
                    if (synced > 0 && ++ticks >= synced) {
                        ticks = 0;
                        frame();
                        next = System.nanoTime();
                    }
                    continue;
                }
                if (r != null) {
                    r.run();
                    if (!running) next = System.nanoTime();
                    continue;
                }
                long wait = next - System.nanoTime();
                if (wait > 0) { Thread.sleep(Math.min(wait / 1_000_000, 4)); continue; }
                frame();
                long now = System.nanoTime();
                if (fast && fastFactor == 0) next = now;
                else next = Math.max(next + (long) (1e9 / fps / (fast ? fastFactor : 1)), now - 100_000_000);
            } catch (InterruptedException ex) {
                return;
            } catch (Exception | OutOfMemoryError ex) {
                fail(ex);
                onChange.run();
            }
        }
    }
}
