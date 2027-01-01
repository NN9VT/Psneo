package com.psneo.tas;

import java.io.*;
import java.util.*;

/** Save slot, lịch sử -1 Frame và ghi input. Không phụ thuộc Android. */
final class TasEngine {
    interface Core {
        void run(int input);
        byte[] save();
        boolean restore(byte[] state);
        void reset();
        Pack.Shot shot();
        void show(Pack.Shot s);
    }

    private static final class Step {
        byte[] state;
        Pack.Shot shot;
        int logSize, replayPos, videoMark;
    }

    static final int MAX_STEPS = 120;
    private static final long MAX_BYTES = 96L << 20;
    private static final int MAGIC = 0x50534E32; // "PSN2"

    private final Core core;
    private final ArrayDeque<Step> history = new ArrayDeque<>();
    private long historyBytes;
    private int[] log = new int[4096];
    private byte[] logState;
    private Pack.Shot logShot;
    volatile int logSize;
    volatile boolean recording;
    volatile int replayPos = -1;

    TasEngine(Core core) { this.core = core; }

    /**
     * Chạy 1 khung. keep = bước khi đang Pause (lưu lại để -1 Frame).
     * videoMark = số khung video trước bước này, -1 nếu không quay Frames.
     * Trả về false khi vừa phát hết log.
     */
    boolean step(int live, boolean keep, int videoMark) throws IOException {
        if (replayPos >= 0 && replayPos >= logSize) {
            replayPos = -1;
            return false;
        }
        int input = replayPos >= 0 ? log[replayPos] : live;
        if (keep) remember(videoMark);
        core.run(input);
        if (replayPos >= 0) replayPos++;
        else if (recording) {
            if (logSize == log.length) log = Arrays.copyOf(log, logSize * 2);
            log[logSize] = input;
            logSize++;
        }
        return true;
    }

    /** Lùi 1 khung. Trả về videoMark của khung bị hủy, -2 nếu không còn lịch sử. */
    int back() throws IOException {
        Step s = history.pollLast();
        if (s == null) return -2;
        historyBytes -= s.state.length + s.shot.data.length;
        restore(s.state);
        core.show(s.shot);
        if (recording && s.logSize < logSize) logSize = s.logSize;
        replayPos = s.replayPos;
        return s.videoMark;
    }

    void clearHistory() {
        history.clear();
        historyBytes = 0;
    }

    void reset() {
        clearHistory();
        recording = false;
        replayPos = -1;
        core.reset();
    }

    void forget() {
        reset0();
        clearLog();
    }

    private void reset0() {
        clearHistory();
        recording = false;
        replayPos = -1;
    }

    void startRec() throws IOException {
        logState = state();
        logShot = core.shot();
        logSize = 0;
        replayPos = -1;
        recording = true;
    }

    void stopRec() { recording = false; }

    void clearLog() {
        recording = false;
        replayPos = -1;
        logSize = 0;
        logState = null;
        logShot = null;
    }

    int[] log() { return Arrays.copyOf(log, logSize); }

    /** Quay về đầu đoạn đã ghi và bắt đầu phát. */
    boolean replay() throws IOException {
        if (logState == null || logSize == 0) return false;
        reset0();
        restore(logState);
        core.show(logShot);
        replayPos = 0;
        return true;
    }

    void save(OutputStream os) throws IOException {
        Pack.Shot s = core.shot();
        byte[] state = state();
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(os));
        out.writeInt(MAGIC);
        out.writeInt(s.w);
        out.writeInt(s.h);
        out.writeInt(s.data.length);
        out.write(s.data);
        out.writeInt(state.length);
        out.write(state);
        out.flush();
    }

    /** Nạp slot: dừng Rec (giữ log), xóa lịch sử, hiện đúng ảnh lúc lưu. */
    void load(InputStream is) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(is));
        Pack.Shot s = readShot(in);
        byte[] state = blob(in);
        reset0();
        restore(state);
        core.show(s);
    }

    static Pack.Shot readShot(DataInputStream in) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("Không phải save của bản này");
        int w = in.readInt(), h = in.readInt();
        if (w <= 0 || h <= 0 || w > 1408 || h > 1152) throw new IOException("Save hỏng");
        return new Pack.Shot(w, h, blob(in));
    }

    private static byte[] blob(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 64 << 20) throw new IOException("Save hỏng");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }

    private void remember(int videoMark) throws IOException {
        Step s = new Step();
        s.state = state();
        s.shot = core.shot();
        s.logSize = logSize;
        s.replayPos = replayPos;
        s.videoMark = videoMark;
        history.add(s);
        historyBytes += s.state.length + s.shot.data.length;
        while (history.size() > MAX_STEPS || (historyBytes > MAX_BYTES && history.size() > 1)) {
            Step old = history.removeFirst();
            historyBytes -= old.state.length + old.shot.data.length;
        }
    }

    private byte[] state() throws IOException {
        byte[] raw = core.save();
        if (raw == null) throw new IOException("Core không lưu được trạng thái");
        return Pack.deflate(raw);
    }

    private void restore(byte[] packed) throws IOException {
        if (!core.restore(Pack.inflate(packed))) throw new IOException("Core không nạp được trạng thái");
    }
}
