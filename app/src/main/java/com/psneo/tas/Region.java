package com.psneo.tas;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.*;

/** Nhận vùng ('J', 'U', 'E') của BIOS và đĩa game. Trả về 0 nếu không chắc. */
final class Region {
    static char ofBios(byte[] rom, String fileName) {
        String s = new String(rom, StandardCharsets.ISO_8859_1);
        Matcher m = Pattern.compile("System ROM Version \\d\\.\\d \\d\\d/\\d\\d/\\d\\d ([AEJ])").matcher(s);
        if (m.find()) return m.group(1).equals("A") ? 'U' : m.group(1).charAt(0);
        // BIOS đời đầu không ghi vùng: đoán theo số máy trong tên file.
        Matcher n = Pattern.compile("scph-?(\\d{3,5})").matcher(fileName.toLowerCase(Locale.ROOT));
        if (!n.find()) return 0;
        int model = Integer.parseInt(n.group(1));
        if (model < 100) return 0;
        return switch (model % 10) {
            case 0 -> 'J';
            case 1 -> 'U';
            case 2 -> 'E';
            case 3 -> model == 5903 ? 'J' : 0;
            default -> 0;
        };
    }

    /** Đời BIOS (ví dụ 4.1 -> 41), 0 nếu không ghi trong file. */
    static int biosVersion(byte[] rom) {
        Matcher m = Pattern.compile("System ROM Version (\\d)\\.(\\d)").matcher(new String(rom, StandardCharsets.ISO_8859_1));
        return m.find() ? Integer.parseInt(m.group(1) + m.group(2)) : 0;
    }

    /** Đọc dòng bản quyền ở đầu đĩa. Chỉ làm được với .cue; .chd và .pbp bị nén. */
    static char ofDisc(File game) {
        if (!game.getName().toLowerCase(Locale.ROOT).endsWith(".cue")) return 0;
        try {
            Matcher f = Pattern.compile("(?im)^\\s*FILE\\s+(?:\"([^\"]+)\"|(\\S+))")
                    .matcher(new String(java.nio.file.Files.readAllBytes(game.toPath()), StandardCharsets.UTF_8));
            if (!f.find()) return 0;
            String name = f.group(1) != null ? f.group(1) : f.group(2);
            byte[] head = new byte[64 * 1024];
            int n = 0;
            try (InputStream in = new FileInputStream(new File(game.getParentFile(), name))) {
                for (int got; n < head.length && (got = in.read(head, n, head.length - n)) > 0; ) n += got;
            }
            return ofLicense(new String(head, 0, n, StandardCharsets.ISO_8859_1));
        } catch (IOException e) {
            return 0;
        }
    }

    static char ofLicense(String head) {
        int at = head.indexOf("Sony Computer Entertainment");
        if (at < 0) return 0;
        String after = head.substring(at, Math.min(head.length(), at + 48));
        if (after.contains("Amer")) return 'U';
        if (after.contains("Euro")) return 'E';
        if (after.contains("Inc.")) return 'J';
        return 0;
    }
}
