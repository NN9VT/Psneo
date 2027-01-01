package com.psneo.tas;

/** Đo nhịp hiện hình: mỗi khung game nên cách khung trước đúng 1/fps giây. Chỉ đo, không can thiệp. */
final class Pacing {
    private static final double TOLERANCE = 4; // ms, nhỏ hơn nửa nhịp quét 120Hz

    private int lastSeq = -1;
    private long lastTime, windowStart;
    private int windowBad;
    int total, bad, perSecond;

    void reset() {
        lastSeq = -1;
        total = bad = perSecond = windowBad = 0;
    }

    /** seq = số thứ tự khung game đang vẽ, time = mốc nhịp quét (ms), period = 1000/fps. */
    void shown(int seq, long time, double period) {
        if (seq == lastSeq) return; // vẽ lại cùng một khung, ví dụ khi chạm nút
        if (lastSeq < 0) windowStart = time;
        else {
            int skipped = seq - lastSeq - 1; // khung game không kịp hiện
            int wrong = skipped + (Math.abs(time - lastTime - period * (skipped + 1)) > TOLERANCE ? 1 : 0);
            total += skipped + 1;
            bad += wrong;
            windowBad += wrong;
        }
        lastSeq = seq;
        lastTime = time;
        if (time - windowStart >= 1000) {
            perSecond = (int) Math.round(windowBad * 1000.0 / (time - windowStart));
            windowBad = 0;
            windowStart = time;
        }
    }

    double percent() { return total == 0 ? 0 : 100.0 * bad / total; }
}
