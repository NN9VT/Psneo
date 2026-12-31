package com.psneo.tas;

import java.util.StringJoiner;

/** Numpad notation: 789 / 456 / 123 + tên nút. */
final class Notation {
    static final String[] NAMES = {"△", "○", "✕", "□", "L1", "L2", "R1", "R2", "SELECT", "START"};
    static final int[] IDS = {9, 8, 0, 1, 10, 12, 11, 13, 2, 3};

    static String frame(int mask) {
        boolean up = (mask & 1 << 4) != 0, down = (mask & 1 << 5) != 0;
        boolean left = (mask & 1 << 6) != 0, right = (mask & 1 << 7) != 0;
        int dir = 5 + (up && !down ? 3 : down && !up ? -3 : 0) + (right && !left ? 1 : left && !right ? -1 : 0);
        StringJoiner j = new StringJoiner("+");
        for (int i = 0; i < IDS.length; i++) if ((mask & 1 << IDS[i]) != 0) j.add(NAMES[i]);
        return dir + j.toString();
    }

    static String text(int[] log, int port, boolean merged) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < log.length; ) {
            int v = (log[i] >>> (port * 16)) & 0xFFFF;
            int n = 1;
            if (merged)
                while (i + n < log.length && ((log[i + n] >>> (port * 16)) & 0xFFFF) == v) n++;
            if (merged) b.append(frame(v)).append("  ×").append(n).append('\n');
            else b.append('F').append(i + 1).append(": ").append(frame(v)).append('\n');
            i += n;
        }
        return b.toString();
    }
}
