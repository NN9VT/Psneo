package com.psneo.tas;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.*;

/** Danh sách cheat GameShark của một game, áp thẳng vào RAM sau mỗi frame. */
final class Cheats {
    static final class Cheat {
        final String name;
        final String code;
        boolean on;
        final int[][] lines; // {loại, địa chỉ, giá trị}

        Cheat(String name, String code, boolean on) {
            this.name = name.replace("\n", " ").trim();
            this.code = code.trim();
            this.on = on;
            this.lines = parse(code);
        }
    }

    private static final Set<Integer> TYPES = Set.of(0x30, 0x80, 0xD0, 0xD1, 0xD2, 0xD3, 0xE0, 0xE1, 0xE2, 0xE3,
            0x10, 0x11, 0x20, 0x21, 0x50);

    /** Mỗi dòng "XXXXXXXX YYYY" (dấu cách hoặc + tùy ý). Ném IllegalArgumentException nếu sai. */
    static int[][] parse(String code) {
        List<int[]> out = new ArrayList<>();
        for (String raw : code.split("\n")) {
            String s = raw.replaceAll("[\\s+:-]", "");
            if (s.isEmpty()) continue;
            if (!s.matches("[0-9A-Fa-f]{12}")) throw new IllegalArgumentException("Dòng sai: " + raw.trim());
            int head = (int) Long.parseLong(s.substring(0, 8), 16);
            int type = head >>> 24;
            if (!TYPES.contains(type)) throw new IllegalArgumentException("Loại code chưa hỗ trợ: " + raw.trim());
            out.add(new int[]{type, head & 0xFFFFFF, Integer.parseInt(s.substring(8), 16)});
        }
        if (out.isEmpty()) throw new IllegalArgumentException("Chưa nhập code");
        int last = out.get(out.size() - 1)[0];
        if (last == 0x50 || (last >= 0xD0 && last <= 0xE3))
            throw new IllegalArgumentException("Code điều kiện / lặp thiếu dòng theo sau");
        return out.toArray(new int[0][]);
    }

    /** Chuỗi lưu trữ: mỗi cheat là "bật\u0001tên\u0001code", cách nhau bằng \u0002. */
    static String store(List<Cheat> list) {
        StringJoiner j = new StringJoiner("\u0002");
        for (Cheat c : list) j.add((c.on ? "1" : "0") + "\u0001" + c.name + "\u0001" + c.code);
        return j.toString();
    }

    static List<Cheat> restore(String s) {
        List<Cheat> list = new ArrayList<>();
        for (String item : s.split("\u0002")) {
            String[] f = item.split("\u0001", 3);
            if (f.length < 3) continue;
            try {
                list.add(new Cheat(f[1], f[2], f[0].equals("1")));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return list;
    }

    static void apply(List<int[][]> codes, ByteBuffer ram) {
        ram.order(ByteOrder.LITTLE_ENDIAN);
        for (int[][] lines : codes) {
            for (int i = 0; i < lines.length; i++) {
                int type = lines[i][0], at = lines[i][1], v = lines[i][2];
                if (type == 0x50) { // lặp: 5000nnss vvvv
                    int[] next = lines[++i];
                    int times = (at >> 8) & 255, step = at & 255;
                    for (int k = 0; k < times; k++) write(ram, next[0], next[1] + k * step, next[2] + k * v);
                } else if (type >= 0xD0) {
                    boolean wide = type < 0xE0;
                    int i16 = index(ram, at, wide ? 2 : 1);
                    int now = wide ? ram.getShort(i16) & 0xFFFF : ram.get(i16) & 255;
                    int want = wide ? v : v & 255;
                    boolean ok = switch (type & 15) {
                        case 0 -> now == want;
                        case 1 -> now != want;
                        case 2 -> now < want;
                        default -> now > want;
                    };
                    // Sai điều kiện thì bỏ qua dòng kế (kèm cả chuỗi điều kiện / lặp đứng trước nó).
                    if (!ok) {
                        while (lines[i + 1][0] >= 0xD0) i++; // điều kiện nối tiếp
                        if (lines[i + 1][0] == 0x50) i++;
                        i++;
                    }
                } else write(ram, type, at, v);
            }
        }
    }

    private static int index(ByteBuffer ram, int address, int size) {
        return Math.min(address & 0x1FFFFF, ram.capacity() - size);
    }

    private static void write(ByteBuffer ram, int type, int at, int v) {
        switch (type) {
            case 0x30 -> ram.put(index(ram, at, 1), (byte) v);
            case 0x80 -> ram.putShort(index(ram, at, 2), (short) v);
            case 0x10, 0x11 -> {
                int i = index(ram, at, 2);
                ram.putShort(i, (short) (ram.getShort(i) + (type == 0x10 ? v : -v)));
            }
            case 0x20, 0x21 -> {
                int i = index(ram, at, 1);
                ram.put(i, (byte) (ram.get(i) + (type == 0x20 ? v : -v)));
            }
            default -> { }
        }
    }
}
