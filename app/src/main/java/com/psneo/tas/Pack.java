package com.psneo.tas;

import java.io.*;
import java.util.zip.*;

/** Nén / giải nén dùng chung. */
final class Pack {
    static byte[] deflate(byte[] raw) {
        Deflater d = new Deflater(Deflater.BEST_SPEED);
        d.setInput(raw);
        d.finish();
        ByteArrayOutputStream out = new ByteArrayOutputStream(raw.length / 4 + 64);
        byte[] buf = new byte[65536];
        while (!d.finished()) out.write(buf, 0, d.deflate(buf));
        d.end();
        return out.toByteArray();
    }

    static byte[] inflate(byte[] packed) throws IOException {
        InflaterInputStream z = new InflaterInputStream(new ByteArrayInputStream(packed));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = z.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** Một khung hình. Lưu RGB565: đủ chính xác cho màu 15 bit của PS1. */
    static final class Shot {
        final int w, h;
        final byte[] data;

        Shot(int w, int h, byte[] data) {
            this.w = w;
            this.h = h;
            this.data = data;
        }

        static Shot of(int[] argb, int w, int h) {
            byte[] raw = new byte[w * h * 2];
            for (int i = 0; i < w * h; i++) {
                int c = argb[i];
                int v = ((c >> 8) & 0xF800) | ((c >> 5) & 0x07E0) | ((c >> 3) & 0x1F);
                raw[i * 2] = (byte) v;
                raw[i * 2 + 1] = (byte) (v >> 8);
            }
            return new Shot(w, h, deflate(raw));
        }

        int[] pixels() throws IOException {
            byte[] raw = inflate(data);
            int[] out = new int[w * h];
            for (int i = 0; i < out.length; i++) {
                int v = (raw[i * 2] & 255) | ((raw[i * 2 + 1] & 255) << 8);
                int r = v >> 11, g = (v >> 5) & 63, b = v & 31;
                out[i] = 0xFF000000 | ((r << 3 | r >> 2) << 16) | ((g << 2 | g >> 4) << 8) | (b << 3 | b >> 2);
            }
            return out;
        }
    }
}
