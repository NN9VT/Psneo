package com.psneo.tas;

import java.io.*;
import java.util.*;
import java.util.zip.*;

/**
 * Logic TAS, không phụ thuộc Android.
 * frame = số khung đã chạy. inputs[i] = nút bấm ở khung thứ i (P1 ở 16 bit thấp, P2 ở 16 bit cao).
 * Lùi khung = nạp keyframe gần nhất phía trước rồi chạy lại theo input đã ghi.
 */
final class TasEngine {
    interface Core {
        void run(int input);
        byte[] save();
        boolean restore(byte[] state);
    }

    static final int KEY_INTERVAL = 30;
    private static final int MAGIC = 0x50535441; // "PSTA"

    private final Core core;
    private final long budget;
    private final TreeMap<Integer, byte[]> keys = new TreeMap<>();
    private long keyBytes;
    private int[] inputs = new int[4096];
    int length, frame, rerecords;
    boolean playing; // true = phát movie, false = đang ghi

    TasEngine(Core core, long budget) {
        this.core = core;
        this.budget = budget;
    }

    /** Gọi một lần ngay sau khi nạp game: mốc khung 0 của movie. */
    void start() throws IOException {
        keys.clear();
        keyBytes = 0;
        length = frame = rerecords = 0;
        playing = false;
        putKey(0, state());
    }

    /** Chạy 1 khung. Trả về false nếu movie đã phát hết. */
    boolean step(int live) throws IOException {
        if (playing) {
            if (frame >= length) return false;
            core.run(inputs[frame]);
        } else {
            if (frame < length) { // ghi đè từ đây
                truncate(frame);
                rerecords++;
            }
            append(live);
            core.run(live);
        }
        frame++;
        if (frame % KEY_INTERVAL == 0 && !keys.containsKey(frame)) putKey(frame, state());
        return true;
    }

    /** Nhảy về một khung đã có trong movie. */
    void seek(int target) throws IOException {
        target = Math.max(0, Math.min(target, length));
        Map.Entry<Integer, byte[]> k = keys.floorEntry(Math.max(0, target - 1)); // chạy ít nhất 1 khung để có hình
        restore(k.getValue());
        for (frame = k.getKey(); frame < target; frame++) core.run(inputs[frame]);
    }

    /** Từ đầu movie, chế độ chỉ phát. */
    void replay() throws IOException {
        seek(0);
        peek();
        playing = true;
    }

    /** Vẽ thử khung kế tiếp để màn hình khớp với trạng thái vừa nạp. */
    private void peek() throws IOException {
        byte[] now = core.save();
        core.run(frame < length ? inputs[frame] : 0);
        if (now == null || !core.restore(now)) throw new IOException("Core không nạp được trạng thái");
    }

    /** Ghi movie (input + trạng thái khung 0). Nếu withState thì kèm trạng thái hiện tại (save slot). */
    void write(OutputStream os, boolean withState) throws IOException {
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(os));
        out.writeInt(MAGIC);
        out.writeInt(rerecords);
        int n = withState ? frame : length;
        out.writeInt(n);
        for (int i = 0; i < n; i++) out.writeInt(inputs[i]);
        writeBlob(out, keys.get(0));
        out.writeBoolean(withState);
        if (withState) writeBlob(out, state());
        out.flush();
    }

    /** Đọc file do write() tạo. Save slot: nhảy tới trạng thái đã lưu. Movie: phát từ đầu. */
    void read(InputStream is) throws IOException {
        DataInputStream in = new DataInputStream(new BufferedInputStream(is));
        if (in.readInt() != MAGIC) throw new IOException("Không phải file PSneo");
        int rr = in.readInt();
        int n = in.readInt();
        if (n < 0 || n > 10_000_000) throw new IOException("File hỏng");
        int[] data = new int[Math.max(4096, n)];
        for (int i = 0; i < n; i++) data[i] = in.readInt();
        byte[] first = readBlob(in);
        boolean withState = in.readBoolean();
        byte[] current = withState ? readBlob(in) : null;

        // Giữ lại các keyframe còn đúng (cùng mốc đầu, cùng input).
        int same = 0;
        if (Arrays.equals(first, keys.get(0)))
            while (same < n && same < length && data[same] == inputs[same]) same++;
        else {
            keys.clear();
            keyBytes = 0;
            putKey(0, first);
        }
        dropKeysAfter(same);
        inputs = data;
        length = n;
        if (withState) {
            restore(current);
            frame = n;
            rerecords = Math.max(rerecords, rr) + 1;
            if (!keys.containsKey(n)) putKey(n, current);
            peek();
            playing = false;
        } else {
            rerecords = rr;
            replay();
        }
    }

    private void append(int v) {
        if (length == inputs.length) inputs = Arrays.copyOf(inputs, length * 2);
        inputs[length++] = v;
    }

    private void truncate(int n) {
        length = n;
        dropKeysAfter(n);
    }

    private void dropKeysAfter(int n) {
        Iterator<byte[]> it = keys.tailMap(n, false).values().iterator();
        while (it.hasNext()) {
            keyBytes -= it.next().length;
            it.remove();
        }
    }

    private void putKey(int at, byte[] data) {
        keys.put(at, data);
        keyBytes += data.length;
        while (keyBytes > budget && keys.size() > 2) {
            // Bỏ keyframe cũ: ưu tiên giữ mốc 0 và mỗi 600 khung.
            Integer victim = null;
            for (int k : keys.keySet()) {
                if (k != 0 && k % 600 != 0 && k != at) { victim = k; break; }
            }
            if (victim == null) victim = keys.higherKey(0);
            keyBytes -= keys.remove(victim).length;
        }
    }

    private byte[] state() throws IOException {
        byte[] raw = core.save();
        if (raw == null) throw new IOException("Core không lưu được trạng thái");
        Deflater d = new Deflater(Deflater.BEST_SPEED);
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (DeflaterOutputStream z = new DeflaterOutputStream(bos, d, 65536)) {
            z.write(raw);
        } finally {
            d.end();
        }
        return bos.toByteArray();
    }

    private void restore(byte[] packed) throws IOException {
        InflaterInputStream z = new InflaterInputStream(new ByteArrayInputStream(packed));
        ByteArrayOutputStream raw = new ByteArrayOutputStream();
        byte[] buf = new byte[65536];
        for (int n; (n = z.read(buf)) > 0; ) raw.write(buf, 0, n);
        if (!core.restore(raw.toByteArray())) throw new IOException("Core không nạp được trạng thái");
    }

    private static void writeBlob(DataOutputStream out, byte[] b) throws IOException {
        out.writeInt(b.length);
        out.write(b);
    }

    private static byte[] readBlob(DataInputStream in) throws IOException {
        int n = in.readInt();
        if (n < 0 || n > 64 << 20) throw new IOException("File hỏng");
        byte[] b = new byte[n];
        in.readFully(b);
        return b;
    }
}
