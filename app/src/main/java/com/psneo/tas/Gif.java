package com.psneo.tas;

import java.io.*;
import java.util.*;

/** Bộ ghi GIF động: mỗi khung một bảng 256 màu (median cut trên màu 15 bit). */
final class Gif {
    private final OutputStream out;
    private final int w, h;

    Gif(OutputStream out, int w, int h) throws IOException {
        this.out = out;
        this.w = w;
        this.h = h;
        out.write("GIF89a".getBytes("US-ASCII"));
        word(w);
        word(h);
        out.write(new byte[]{0x70, 0, 0});
        out.write(new byte[]{0x21, (byte) 0xFF, 11});
        out.write("NETSCAPE2.0".getBytes("US-ASCII"));
        out.write(new byte[]{3, 1, 0, 0, 0});
    }

    void frame(int[] argb, int centis) throws IOException {
        int[] count = new int[32768];
        for (int c : argb) count[key(c)]++;
        int n = 0;
        for (int c : count) if (c > 0) n++;
        int[] colors = new int[n];
        for (int i = 0, k = 0; i < 32768; i++) if (count[i] > 0) colors[k++] = i;

        List<int[]> boxes = new ArrayList<>();
        boxes.add(colors);
        while (boxes.size() < 256) {
            int best = -1, bestShift = 0;
            long bestScore = 0;
            for (int i = 0; i < boxes.size(); i++) {
                int[] box = boxes.get(i);
                if (box.length < 2) continue;
                for (int shift = 0; shift <= 10; shift += 5) {
                    int lo = 31, hi = 0;
                    for (int c : box) {
                        int v = c >> shift & 31;
                        lo = Math.min(lo, v);
                        hi = Math.max(hi, v);
                    }
                    long score = (long) (hi - lo) * box.length;
                    if (score > bestScore) { bestScore = score; best = i; bestShift = shift; }
                }
            }
            if (best < 0) break;
            int[] box = boxes.get(best);
            final int shift = bestShift;
            int[] sorted = Arrays.stream(box).boxed()
                    .sorted(Comparator.comparingInt(c -> c >> shift & 31)).mapToInt(Integer::intValue).toArray();
            boxes.set(best, Arrays.copyOfRange(sorted, 0, sorted.length / 2));
            boxes.add(Arrays.copyOfRange(sorted, sorted.length / 2, sorted.length));
        }
        byte[] palette = new byte[768];
        byte[] map = new byte[32768];
        for (int i = 0; i < boxes.size(); i++) {
            long r = 0, g = 0, b = 0, t = 0;
            for (int c : boxes.get(i)) {
                r += (long) (c >> 10 & 31) * count[c];
                g += (long) (c >> 5 & 31) * count[c];
                b += (long) (c & 31) * count[c];
                t += count[c];
                map[c] = (byte) i;
            }
            if (t == 0) continue;
            palette[i * 3] = (byte) (r * 255 / (31 * t));
            palette[i * 3 + 1] = (byte) (g * 255 / (31 * t));
            palette[i * 3 + 2] = (byte) (b * 255 / (31 * t));
        }
        out.write(new byte[]{0x21, (byte) 0xF9, 4, 4});
        word(centis);
        out.write(new byte[]{0, 0, 0x2C, 0, 0, 0, 0});
        word(w);
        word(h);
        out.write(0x87);
        out.write(palette);
        lzw(argb, map);
    }

    void finish() throws IOException {
        out.write(0x3B);
        out.flush();
    }

    private static int key(int c) { return (c >> 9 & 0x7C00) | (c >> 6 & 0x3E0) | (c >> 3 & 31); }

    private void word(int v) throws IOException {
        out.write(v & 255);
        out.write(v >> 8 & 255);
    }

    private final byte[] block = new byte[255];
    private int blockLen, bits, bitCount;

    private void code(int c, int size) throws IOException {
        bits |= c << bitCount;
        bitCount += size;
        while (bitCount >= 8) {
            put(bits & 255);
            bits >>>= 8;
            bitCount -= 8;
        }
    }

    private void put(int b) throws IOException {
        block[blockLen++] = (byte) b;
        if (blockLen == 255) flushBlock();
    }

    private void flushBlock() throws IOException {
        if (blockLen == 0) return;
        out.write(blockLen);
        out.write(block, 0, blockLen);
        blockLen = 0;
    }

    private void lzw(int[] argb, byte[] map) throws IOException {
        final int clear = 256, eoi = 257;
        out.write(8);
        HashMap<Integer, Integer> dict = new HashMap<>();
        int size = 9, next = 258;
        bits = bitCount = 0;
        code(clear, size);
        int prefix = map[key(argb[0])] & 255;
        for (int i = 1; i < w * h; i++) {
            int k = map[key(argb[i])] & 255;
            Integer found = dict.get(prefix << 8 | k);
            if (found != null) { prefix = found; continue; }
            code(prefix, size);
            if (next < 4096) {
                if (next == 1 << size) size++;
                dict.put(prefix << 8 | k, next++);
            } else {
                code(clear, size);
                dict.clear();
                size = 9;
                next = 258;
            }
            prefix = k;
        }
        code(prefix, size);
        if (next < 4096 && next == 1 << size) size++;
        code(eoi, size);
        if (bitCount > 0) put(bits & 255);
        flushBlock();
        out.write(0);
    }
}
