package com.psneo.tas;

/** Co giãn âm thanh stereo vài phần nghìn (nội suy tuyến tính), nối liền giữa các đoạn. */
final class Resampler {
    private double pos; // vị trí đọc, tính từ mẫu cuối của đoạn trước
    private short lastL, lastR;

    /** step = số mẫu vào cho mỗi mẫu ra: lớn hơn 1 thì đầu ra ngắn hơn. */
    short[] process(short[] in, double step) {
        int n = in.length / 2;
        if (n == 0) return in;
        short[] out = new short[((int) (n / step) + 2) * 2];
        int m = 0;
        while (pos < n) {
            int i = (int) pos; // 0 = mẫu cuối đoạn trước, k = in[k - 1]
            double f = pos - i;
            int l0 = i == 0 ? lastL : in[(i - 1) * 2], r0 = i == 0 ? lastR : in[(i - 1) * 2 + 1];
            out[m++] = (short) Math.round(l0 + (in[i * 2] - l0) * f);
            out[m++] = (short) Math.round(r0 + (in[i * 2 + 1] - r0) * f);
            pos += step;
        }
        pos -= n;
        lastL = in[(n - 1) * 2];
        lastR = in[(n - 1) * 2 + 1];
        return java.util.Arrays.copyOf(out, m);
    }

    /** Số lần quét màn hình cho mỗi khung game, 0 nếu màn không khớp (ví dụ game 50 fps trên màn 60Hz). */
    static int divider(double hz, double fps) {
        int n = (int) Math.round(hz / fps);
        return n >= 1 && Math.abs(hz / n - fps) / fps < 0.02 ? n : 0;
    }
}
