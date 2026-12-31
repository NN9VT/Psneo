package com.psneo.tas;

import android.graphics.Bitmap;
import android.media.*;
import java.io.File;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Luồng giả lập: chỉ luồng này được gọi vào core và TasEngine. */
final class Emulator extends Thread {
    interface Task { void run(TasEngine e) throws Exception; }

    final TasEngine engine = new TasEngine(new TasEngine.Core() {
        public void run(int input) { Native.run(input); }
        public byte[] save() { return Native.save(); }
        public boolean restore(byte[] s) { return Native.restore(s); }
    }, 160L << 20);

    final Bitmap screen = Bitmap.createBitmap(1024, 576, Bitmap.Config.ARGB_8888);
    volatile int videoW, videoH, measured, liveInput, speed = 100;
    volatile boolean running, sound = true;
    volatile String game;
    Runnable onChange = () -> {};
    private final Consumer<String> error;
    private final LinkedBlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
    private AudioTrack track;
    private double fps = 60;

    Emulator(Consumer<String> error) {
        super("emulator");
        this.error = error;
    }

    void post(Task t) {
        queue.add(() -> {
            if (game == null) return;
            try { t.run(engine); } catch (Exception | OutOfMemoryError ex) { fail(ex); }
        });
    }

    void load(String core, File file, String systemDir) {
        queue.add(() -> {
            running = false;
            game = null;
            videoW = videoH = 0;
            try {
                if (!Native.load(core, file.getPath(), systemDir)) {
                    error.accept("Không mở được game. Kiểm tra file .cue/.bin và BIOS.");
                } else {
                    fps = Native.fps();
                    openAudio(Native.sampleRate());
                    Native.run(0); // khởi động 1 khung trước khi lấy mốc 0
                    engine.start();
                    game = file.getName().replaceFirst("\\.[^.]+$", "");
                    refresh();
                }
            } catch (Exception | OutOfMemoryError ex) {
                fail(ex);
            }
            onChange.run();
        });
    }

    void stepOnce() {
        post(e -> {
            running = false;
            e.step(liveInput);
            refresh();
        });
    }

    void stepBack() {
        post(e -> {
            running = false;
            e.seek(e.frame - 1);
            refresh();
        });
    }

    void refresh() {
        synchronized (screen) {
            int size = Native.video(screen);
            if (size != 0) { videoW = size >> 16; videoH = size & 0xFFFF; }
        }
        onChange.run();
    }

    private void fail(Throwable ex) {
        running = false;
        error.accept("Lỗi: " + ex.getMessage());
    }

    private void openAudio(int rate) {
        if (track != null) track.release();
        int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setBufferSizeInBytes(min * 3).build();
        track.play();
    }

    @Override
    public void run() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY);
        long mark = System.nanoTime();
        int count = 0;
        long next = System.nanoTime();
        while (true) {
            try {
                Runnable r = running && game != null ? queue.poll() : queue.take();
                if (r != null) { r.run(); next = System.nanoTime(); continue; }
                long wait = next - System.nanoTime();
                if (wait > 0) { Thread.sleep(Math.min(wait / 1_000_000, 4), 0); continue; }
                if (!engine.step(liveInput)) {
                    running = false;
                    error.accept("Hết movie");
                } else if (sound && speed == 100) {
                    short[] a = Native.audio();
                    track.write(a, 0, a.length, AudioTrack.WRITE_NON_BLOCKING);
                }
                count++;
                long now = System.nanoTime();
                if (now - mark >= 1_000_000_000L) { // đo tốc độ thật để biết còn lag không
                    measured = (int) Math.round(count * 1e9 / (now - mark));
                    mark = now;
                    count = 0;
                }
                refresh();
                next = Math.max(next + (long) (1e9 / fps * 100 / speed), System.nanoTime() - 100_000_000);
            } catch (InterruptedException ex) {
                return;
            } catch (Exception | OutOfMemoryError ex) {
                fail(ex);
            }
        }
    }
}
