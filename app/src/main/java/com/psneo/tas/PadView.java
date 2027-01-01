package com.psneo.tas;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.*;
import android.widget.OverScroller;
import java.util.*;

/** Toàn bộ giao diện, vẽ trên khung thiết kế rộng 1080; cuộn dọc được nếu màn hình thấp. */
final class PadView extends View {
    private static final int LIBRARY_TOP = 1875, ROWS_TOP = 1955, ROW = 150;
    private static final int BG = 0xFF0E1015, CARD = 0xFF171A22, LINE = 0xFF343946,
            TEXT = 0xFFE2E6EE, DIM = 0xFF8D98AC, ORANGE = 0xFFFF6A00, GREEN = 0xFF10C98F,
            SKY = 0xFF8ED4F5, RED = 0xFFE5354F;
    private static final int DIRS = 0xF0;
    private static final long RESET_HOLD = 3000, DOUBLE_TAP = 300;

    private static final class Button {
        final RectF r;
        final String key;
        final int mask; // nút tay cầm, 0 = nút chức năng
        Button(String key, int mask, float l, float t, float rr, float b) {
            this.key = key; this.mask = mask; r = new RectF(l, t, rr, b);
        }
    }

    private final MainActivity app;
    private final Emulator emu;
    private final SharedPreferences prefs;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), bmp = new Paint();
    private final List<Button> buttons = new ArrayList<>();
    private final Map<Integer, Button> down = new HashMap<>();  // ngón tay -> nút
    private final Map<Integer, PointF> stick = new HashMap<>(); // ngón tay trên joystick
    private final PointF dpad = new PointF(256, 1640);
    private final int[] held = new int[2];
    private final Map<String, Long> lastTap = new HashMap<>();
    private int port;
    private boolean scanlines;
    private float scale = 1, ox, oy;
    private Runnable repeat;
    private long resetStart;
    private boolean longDone;
    private int tapPointer = -1; // chạm vào thư viện: nhấc tay không kéo thì mới tính là bấm
    private float tapX, tapY;
    private long scanStart;
    private String heldGame; // game đang bị đè trong thư viện
    private long heldSince;
    private final Runnable deleteGame;
    private final Runnable exitGame;

    private final OverScroller scroller;
    private VelocityTracker velocity;
    private int scrollPointer = -1, scroll;
    private float scrollY0;

    PadView(MainActivity app, Emulator emu) {
        super(app);
        this.app = app;
        this.emu = emu;
        scroller = new OverScroller(app);
        prefs = app.getSharedPreferences("pad", Context.MODE_PRIVATE);
        scanlines = prefs.getBoolean("scanlines", false);
        emu.scale2x = prefs.getBoolean("scale2x", false);
        emu.deinterlace = prefs.getBoolean("deinterlace", false);
        emu.highRes = prefs.getBoolean("highRes", false);
        exitGame = () -> { // giữ Reset đủ 3 giây: tắt hẳn game
            resetStart = 0;
            app.getSystemService(Vibrator.class).vibrate(VibrationEffect.createOneShot(60, 80));
            down.values().removeIf(b -> b.key.equals("reset"));
            clearHold();
            emu.exit();
        };
        deleteGame = () -> { // đè đủ 3 giây mới xóa
            app.getSystemService(Vibrator.class).vibrate(VibrationEffect.createOneShot(60, 80));
            app.removeFromLibrary(heldGame);
            heldGame = null;
            tapPointer = -1;
            invalidate();
        };
        add("scan", 0, 39, 140, 142, 243);
        add("sound", 0, 155, 140, 258, 243);
        add("reset", 0, 271, 140, 431, 243);
        add("log", 0, 444, 140, 547, 243);
        add("rec", 0, 560, 140, 720, 243);
        add("video", 0, 800, 140, 1041, 243);
        add("save", 0, 29, 1053, 157, 1155);
        add("load", 0, 167, 1053, 295, 1155);
        add("fast", 0, 305, 1053, 433, 1155);
        add("pause", 0, 443, 1053, 603, 1155);
        add("back", 0, 613, 1053, 827, 1155);
        add("next", 0, 837, 1053, 1052, 1155);
        add("cheat", 0, 885, 22, 1041, 118);
        add("macros", 0, 58, 1203, 154, 1311);
        for (int i = 0; i < 4; i++) add("m" + i, 0, 172 + 217 * i, 1203, 371 + 217 * i, 1311);
        add("g", 1 << 12, 58, 1327, 278, 1417);
        add("g", 1 << 10, 296, 1327, 516, 1417);
        add("g", 1 << 11, 566, 1327, 786, 1417);
        add("g", 1 << 13, 804, 1327, 1022, 1417);
        add("p1", 0, 483, 1458, 593, 1552);
        add("p2", 0, 593, 1458, 703, 1552);
        add("g", 1 << 2, 492, 1610, 692, 1715);
        add("g", 1 << 3, 492, 1735, 692, 1840);
        circle(9, 882, 1538);
        circle(8, 984, 1640);
        circle(0, 882, 1742);
        circle(1, 780, 1640);
    }

    private void add(String k, int mask, float l, float t, float r, float b) {
        buttons.add(new Button(k, mask, l, t, r, b));
    }

    private void circle(int id, float x, float y) {
        add("c", 1 << id, x - 66, y - 66, x + 66, y + 66);
    }

    int macro(int i) { return prefs.getInt("m" + i, 0); }

    void setMacro(int i, int mask) {
        prefs.edit().putInt("m" + i, mask).apply();
        invalidate();
    }

    void releaseAll() {
        down.clear();
        stick.clear();
        stopRepeat();
        resetStart = scanStart = 0;
        removeCallbacks(exitGame);
        cancelDelete();
        update();
    }

    void clearHold() {
        held[0] = held[1] = 0;
        update();
    }

    private int direction(PointF f) {
        float dx = f.x - dpad.x, dy = f.y - dpad.y;
        float d = (float) Math.hypot(dx, dy);
        int m = 0;
        if (d < 50) return 0;
        // Mỗi hướng chiếm cung 135 độ, phần chồng nhau là đi chéo.
        if (dy / d < -0.383f) m |= 1 << 4;
        if (dy / d > 0.383f) m |= 1 << 5;
        if (dx / d < -0.383f) m |= 1 << 6;
        if (dx / d > 0.383f) m |= 1 << 7;
        return m;
    }

    private int stickMask() {
        int m = 0;
        for (PointF f : stick.values()) m |= direction(f);
        return m;
    }

    private void update() {
        int[] now = {held[0], held[1]};
        int touch = stickMask();
        for (Button b : down.values()) touch |= b.mask;
        // Đang bấm hướng khác thì hướng đó thay cho hướng đang giữ.
        if ((touch & DIRS) != 0) now[port] &= ~DIRS;
        now[port] |= touch;
        emu.liveInput = now[0] | (now[1] << 16);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        scale = w / 1080f;
        ox = 0;
        oy = getPaddingTop();
        scroll = Math.min(scroll, maxScroll());
    }

    private int maxScroll() {
        int content = ROWS_TOP + Math.max(1, app.library().size()) * ROW + 30;
        return Math.max(0, (int) (content * scale) - (getHeight() - getPaddingTop() - getPaddingBottom()));
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scroll = scroller.getCurrY();
            postInvalidateOnAnimation();
        }
    }

    private float designX(float x) { return (x - ox) / scale; }
    private float designY(float y) { return (y - oy + scroll) / scale; }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked(), i = e.getActionIndex(), id = e.getPointerId(i);
        if (velocity == null) velocity = VelocityTracker.obtain();
        velocity.addMovement(e);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            boolean flinging = !scroller.isFinished();
            scroller.forceFinished(true);
            if (!flinging && designY(e.getY(i)) > LIBRARY_TOP) {
                tapPointer = id;
                tapX = e.getX(i);
                tapY = e.getY(i);
                heldSince = SystemClock.uptimeMillis();
                heldGame = gameAt(designX(tapX), designY(tapY));
                if (heldGame != null) postDelayed(deleteGame, RESET_HOLD);
            }
            if (!press(id, designX(e.getX(i)), designY(e.getY(i))) && scrollPointer < 0) {
                scrollPointer = id;
                scrollY0 = e.getY(i);
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int k = 0; k < e.getPointerCount(); k++) {
                int pid = e.getPointerId(k);
                PointF f = stick.get(pid);
                if (f != null) f.set(designX(e.getX(k)), designY(e.getY(k)));
                if (pid == tapPointer && Math.hypot(e.getX(k) - tapX, e.getY(k) - tapY)
                        >= ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                    tapPointer = -1; // đang cuộn: hủy bấm / đè
                    cancelDelete();
                }
                if (pid == scrollPointer) {
                    scroll = Math.max(0, Math.min(maxScroll(), scroll + (int) (scrollY0 - e.getY(k))));
                    scrollY0 = e.getY(k);
                }
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            if (id == tapPointer) {
                // Đè dở chừng rồi thả thì không làm gì.
                if (SystemClock.uptimeMillis() - heldSince < 500) tapLibrary(designX(e.getX(i)), designY(e.getY(i)));
                cancelDelete();
                tapPointer = -1;
            }
            if (id == scrollPointer) {
                velocity.computeCurrentVelocity(1000);
                scroller.fling(0, scroll, 0, (int) -velocity.getYVelocity(id), 0, 0, 0, maxScroll());
                scrollPointer = -1;
            }
            stick.remove(id);
            Button b = down.remove(id);
            if (b != null) release(b);
        } else if (action == MotionEvent.ACTION_CANCEL) {
            scrollPointer = tapPointer = -1;
            cancelDelete();
            releaseAll();
        }
        update();
        return true;
    }

    private boolean doubleTap(String key) {
        long now = SystemClock.uptimeMillis();
        Long last = lastTap.get(key);
        boolean yes = last != null && now - last < DOUBLE_TAP;
        if (yes) lastTap.remove(key);
        else lastTap.put(key, now);
        return yes;
    }

    private boolean enabled(Button b) {
        boolean loaded = emu.game != null;
        boolean normal = emu.video.active == Video.Mode.NORMAL;
        return switch (b.key) {
            case "back", "next" -> loaded && !emu.running && !normal;
            case "fast" -> loaded && !normal;
            // Chỉ còn bấm được khi game lỡ đứng (ví dụ phát lại hết) để chạy tiếp.
            case "pause" -> loaded && (!normal || !emu.running);
            case "save", "load", "reset", "rec", "cheat" -> loaded;
            case "video" -> loaded || emu.video.kept != Video.Mode.NONE;
            case "log" -> emu.engine.logSize > 0;
            default -> true;
        };
    }

    /** Trả về false nếu chạm vào khoảng trống (để cuộn trang). */
    private boolean press(int id, float x, float y) {
        if (Math.hypot(x - dpad.x, y - dpad.y) <= 210) {
            PointF f = new PointF(x, y);
            stick.put(id, f);
            int m = direction(f);
            if (m != 0 && emu.game != null && !emu.running && doubleTap("dir" + port + ":" + m))
                held[port] = (held[port] & DIRS) == m ? held[port] & ~DIRS : (held[port] & ~DIRS) | m;
            return true;
        }
        if (emu.game == null && x > 30 && x < 1052 && y > 268 && y < 1032) {
            if (y > 590 && y < 700 && x > 350 && x < 730) { app.pickGame(); return true; }
            if (y > 720 && y < 800) { app.pickBios(); return true; }
            return false;
        }
        for (Button b : buttons) {
            if (!b.r.contains(x, y)) continue;
            if (!enabled(b)) return true;
            if (b.key.startsWith("m") && b.key.length() == 2) {
                int n = b.key.charAt(1) - '0';
                if (macro(n) == 0) { app.editMacro(n); return true; }
                b = new Button(b.key, macro(n), b.r.left, b.r.top, b.r.right, b.r.bottom);
            }
            down.put(id, b);
            // Giữ bằng bấm đúp khi Pause; không áp dụng cho SELECT và START.
            if (b.mask != 0 && (b.mask & 0b1100) == 0 && emu.game != null && !emu.running
                    && doubleTap(b.key + port + ":" + b.mask))
                held[port] ^= b.mask;
            if (b.key.equals("next") || b.key.equals("back")) {
                update();
                startRepeat(b.key.equals("next"));
            } else if (b.key.equals("fast")) {
                longDone = false;
                stopRepeat();
                repeat = () -> { longDone = true; app.fastSpeed(); };
                postDelayed(repeat, 500);
            } else if (b.key.equals("scan")) {
                longDone = false;
                stopRepeat();
                scanStart = SystemClock.uptimeMillis();
                repeat = () -> { // đè đủ 3 giây: mở menu bộ lọc
                    longDone = true;
                    scanStart = 0;
                    app.getSystemService(Vibrator.class).vibrate(VibrationEffect.createOneShot(60, 80));
                    down.values().removeIf(other -> other.key.equals("scan"));
                    filterMenu();
                };
                postDelayed(repeat, RESET_HOLD);
            } else if (b.key.equals("reset")) {
                resetStart = SystemClock.uptimeMillis();
                postDelayed(exitGame, RESET_HOLD);
            }
            return true;
        }
        return false;
    }

    private String gameAt(float x, float y) {
        if (y < ROWS_TOP || x < 30 || x > 1052) return null;
        List<String> games = app.library();
        int i = (int) ((y - ROWS_TOP) / ROW);
        return i < games.size() ? games.get(i) : null;
    }

    private void cancelDelete() {
        removeCallbacks(deleteGame);
        heldGame = null;
    }

    private void tapLibrary(float x, float y) {
        String game = gameAt(x, y);
        if (game != null) app.playFromLibrary(game);
    }

    private final Map<String, Bitmap> thumbs = new HashMap<>();
    private final Map<String, Long> thumbTimes = new HashMap<>();

    private Bitmap thumb(String game) {
        java.io.File f = app.thumbnail(game);
        long time = f.lastModified();
        if (!Long.valueOf(time).equals(thumbTimes.get(game))) {
            thumbTimes.put(game, time);
            thumbs.put(game, time == 0 ? null : BitmapFactory.decodeFile(f.getPath()));
        }
        return thumbs.get(game);
    }

    private void drawLibrary(Canvas c) {
        text(c, "Thư viện game", 540, LIBRARY_TOP + 25, 40, TEXT);
        text(c, "Đè 3 giây để xóa", 540, LIBRARY_TOP + 65, 28, DIM);
        List<String> games = app.library();
        if (games.isEmpty()) text(c, "Game đã mở sẽ hiện ở đây", 540, ROWS_TOP + 50, 34, DIM);
        for (int i = 0; i < games.size(); i++) {
            float top = ROWS_TOP + i * ROW;
            String path = games.get(i);
            String name = new java.io.File(path).getName().replaceFirst("\\.[^.]+$", "");
            boolean current = name.equals(emu.game);
            box(c, new RectF(30, top, 1052, top + ROW - 12), CARD, LINE, 24);
            RectF picture = new RectF(42, top + 9, 202, top + ROW - 21);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF000000);
            c.drawRect(picture, p);
            Bitmap image = thumb(path);
            if (image != null) c.drawBitmap(image, null, picture, bmp);
            p.setTextSize(36);
            int fit = p.breakText(name, true, 790, null);
            if (fit < name.length()) name = name.substring(0, Math.max(0, fit - 1)) + "…";
            p.setColor(current ? ORANGE : TEXT);
            p.setTextAlign(Paint.Align.LEFT);
            c.drawText(name, 232, top + 82, p);
            if (path.equals(heldGame)) {
                float part = Math.min(1f, (SystemClock.uptimeMillis() - heldSince) / (float) RESET_HOLD);
                p.setStyle(Paint.Style.FILL);
                p.setColor(RED);
                c.drawRect(232, top + ROW - 34, 232 + 790 * part, top + ROW - 24, p);
                postInvalidateOnAnimation();
            }
        }
    }

    private void filterMenu() {
        boolean[] on = {emu.scale2x, emu.deinterlace, emu.highRes};
        String[] keys = {"scale2x", "deinterlace", "highRes"};
        new android.app.AlertDialog.Builder(app).setTitle("Bộ lọc hình")
                .setMultiChoiceItems(new String[]{"Bo cạnh (Scale2x)", "Khử sọc", "Độ phân giải 2x (mở lại game)"}, on,
                        (d, i, checked) -> {
                            prefs.edit().putBoolean(keys[i], checked).apply();
                            if (i == 0) emu.scale2x = checked;
                            else if (i == 1) emu.deinterlace = checked;
                            else emu.highRes = checked;
                            emu.refilter();
                        })
                .setPositiveButton("Xong", null).show();
        releaseAll();
    }

    private void startRepeat(boolean forward) {
        stopRepeat();
        repeat = new Runnable() {
            boolean first = true;
            public void run() {
                if (forward) emu.stepForward();
                else emu.stepBack();
                postDelayed(this, first ? 400 : 110);
                first = false;
            }
        };
        repeat.run();
    }

    private void stopRepeat() {
        if (repeat != null) removeCallbacks(repeat);
        repeat = null;
    }

    private void release(Button b) {
        switch (b.key) {
            case "next", "back" -> stopRepeat();
            case "fast" -> {
                stopRepeat();
                if (!longDone) emu.fast = !emu.fast;
            }
            case "cheat" -> app.cheats();
            case "save" -> app.slots(true);
            case "load" -> app.slots(false);
            case "pause" -> emu.togglePause();
            case "reset" -> {
                removeCallbacks(exitGame);
                // Bấm nhanh = Reset. Giữ dở chừng rồi thả = hủy.
                if (resetStart != 0 && SystemClock.uptimeMillis() - resetStart < 500) {
                    clearHold();
                    emu.reset();
                }
                resetStart = 0;
            }
            case "rec" -> app.toggleRec();
            case "log" -> app.showLog();
            case "video" -> app.videoButton();
            case "scan" -> {
                stopRepeat();
                if (!longDone && SystemClock.uptimeMillis() - scanStart < 500) {
                    scanlines = !scanlines;
                    prefs.edit().putBoolean("scanlines", scanlines).apply();
                }
                scanStart = 0;
            }
            case "sound" -> emu.sound = !emu.sound;
            case "macros" -> app.macros();
            case "p1" -> port = 0;
            case "p2" -> port = 1;
        }
    }

    private void box(Canvas c, RectF r, int fill, int stroke, float radius) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(fill);
        c.drawRoundRect(r, radius, radius, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        p.setColor(stroke);
        c.drawRoundRect(r, radius, radius, p);
        p.setStyle(Paint.Style.FILL);
    }

    private void text(Canvas c, String s, float x, float y, float size, int color) {
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        p.setTextSize(size);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, x, y - (p.ascent() + p.descent()) / 2, p);
    }

    @Override
    protected void onDraw(Canvas c) {
        c.drawColor(BG);
        c.save();
        c.clipRect(0, getPaddingTop(), getWidth(), getHeight() - getPaddingBottom());
        c.translate(ox, oy - scroll);
        c.scale(scale, scale);
        TasEngine t = emu.engine;
        Video v = emu.video;

        emu.refreshHz = getDisplay().getRefreshRate();
        text(c, "PSneo TAS · Beetle PSX", 540, 40, 36, DIM);
        String status = "Chưa nạp game";
        if (emu.game != null) {
            status = emu.running ? "ĐANG CHẠY · " + emu.measured + " fps" : "PAUSE";
            if (t.replayPos >= 0) status += " · PHÁT " + t.replayPos + "/" + t.logSize;
            else if (t.recording) status += " · REC " + t.logSize + "f";
        }
        p.setTextSize(36);
        float statusWidth = p.measureText(status); // không để chữ đè lên nút Cheat
        text(c, status, 540, 95, statusWidth > 660 ? 36 * 660 / statusWidth : 36, GREEN);
        p.setColor(LINE);
        p.setStrokeWidth(3);
        c.drawLine(760, 145, 760, 238, p);

        RectF frame = new RectF(30, 268, 1052, 1032);
        box(c, frame, 0xFF000000, LINE, 40);
        if (emu.game != null && emu.videoW > 0) {
            // Hình 4:3 nằm trong khung cố định.
            RectF dst = new RectF(31, 269, 1051, 1031);
            float wide = (dst.width() - dst.height() * 4 / 3) / 2;
            dst.inset(Math.max(0, wide), 0);
            synchronized (emu.screen) {
                boolean filtered = emu.viewW > 0;
                c.drawBitmap(filtered ? emu.view : emu.screen,
                        new Rect(0, 0, filtered ? emu.viewW : emu.videoW, filtered ? emu.viewH : emu.videoH), dst, bmp);
            }
            if (scanlines) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x66000000);
                for (int i = 0; i < 240; i++) {
                    float y = dst.top + dst.height() * i / 240;
                    c.drawRect(dst.left, y + 1.8f, dst.right, y + dst.height() / 240, p);
                }
            }
        } else if (emu.game == null) {
            text(c, "Nạp game và BIOS", 540, 520, 46, TEXT);
            box(c, new RectF(350, 590, 730, 690), ORANGE, ORANGE, 30);
            text(c, "Chọn game", 540, 640, 42, BG);
            text(c, app.hasBios() ? app.biosSummary() + "  (chạm để đổi thư mục)" : "Chạm để chọn thư mục BIOS", 540, 760, 36,
                    app.hasBios() ? GREEN : DIM);
        }

        box(c, new RectF(30, 1174, 1052, 1860), CARD, LINE, 40);
        for (Button b : buttons) draw(c, b);
        drawStick(c);
        drawLibrary(c);
        c.restore();

        if (resetStart != 0 || v.active == Video.Mode.NORMAL) postInvalidateDelayed(resetStart != 0 ? 16 : 500);
    }

    private void draw(Canvas c, Button b) {
        boolean pressed = down.values().stream().anyMatch(d -> d.r.equals(b.r));
        boolean hold = b.mask != 0 && (held[port] & b.mask) == b.mask;
        float x = b.r.centerX(), y = b.r.centerY();
        if (b.key.equals("c")) {
            int id = Integer.numberOfTrailingZeros(b.mask);
            int color = id == 9 ? GREEN : id == 8 ? 0xFFE0365F : id == 0 ? 0xFF1C8FD6 : 0xFFD6609F;
            p.setStyle(Paint.Style.FILL);
            p.setColor(pressed || hold ? color : CARD);
            c.drawCircle(x, y, 66, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(6);
            p.setColor(hold ? 0xFFFFFFFF : color);
            c.drawCircle(x, y, 66, p);
            text(c, id == 9 ? "△" : id == 8 ? "○" : id == 0 ? "✕" : "□", x, y, 60, pressed || hold ? BG : color);
            return;
        }
        boolean macro = b.key.startsWith("m") && b.key.length() == 2;
        int m = macro ? macro(b.key.charAt(1) - '0') : 0;
        if (macro) hold = m != 0 && (held[port] & m) == m;
        boolean on = pressed || hold
                || (b.key.equals("p1") && port == 0) || (b.key.equals("p2") && port == 1)
                || (b.key.equals("scan") && scanlines)
                || (b.key.equals("fast") && emu.fast)
                || (b.key.equals("cheat") && !emu.cheats.isEmpty())
                || (b.key.equals("rec") && emu.engine.recording);
        if (b.key.equals("log") && !enabled(b)) return; // chỉ hiện khi có dữ liệu
        boolean off = !enabled(b);
        int fill = on ? (b.key.equals("rec") ? RED : ORANGE)
                : b.key.equals("next") ? ORANGE : b.key.equals("back") ? SKY : CARD;
        if (off) fill = b.key.equals("next") ? 0xFF5C300F : b.key.equals("back") ? 0xFF2B4753 : CARD;
        box(c, b.r, fill, hold ? 0xFFFFFFFF : on ? fill : LINE, 24);
        int color = off ? 0xFF5A6273 : on || b.key.equals("next") || b.key.equals("back") ? BG : TEXT;

        if (b.key.equals("scan") && scanStart != 0) {
            float part = Math.min(1f, (SystemClock.uptimeMillis() - scanStart) / (float) RESET_HOLD);
            p.setStyle(Paint.Style.FILL);
            p.setColor(RED);
            c.drawRect(b.r.left + 8, b.r.bottom - 18, b.r.left + 8 + (b.r.width() - 16) * part, b.r.bottom - 6, p);
            postInvalidateOnAnimation();
        }
        if (b.key.equals("reset") && resetStart != 0) {
            float part = Math.min(1f, (SystemClock.uptimeMillis() - resetStart) / (float) RESET_HOLD);
            p.setStyle(Paint.Style.FILL);
            p.setColor(RED);
            c.drawRect(b.r.left + 8, b.r.bottom - 18, b.r.left + 8 + (b.r.width() - 16) * part, b.r.bottom - 6, p);
        }
        if (macro) {
            StringJoiner j = new StringJoiner("+");
            if ((m & DIRS) != 0) j.add(Notation.frame(m & DIRS));
            for (int i = 0; i < Notation.IDS.length; i++) if ((m & (1 << Notation.IDS[i])) != 0) j.add(Notation.NAMES[i]);
            text(c, String.valueOf(b.key.charAt(1) - '0' + 1), x, y - 22, 38, color);
            text(c, m == 0 ? "Trống" : j.toString(), x, y + 25, 28, on ? BG : DIM);
            return;
        }
        String label = switch (b.key) {
            case "scan" -> "CRT";
            case "sound" -> emu.sound ? "🔊" : "🔇";
            case "reset" -> "⟳ Reset";
            case "log" -> "LOG";
            case "rec" -> emu.engine.recording ? "■ Rec" : "● Rec";
            case "video" -> videoLabel();
            case "fast" -> "⏩" + (emu.fastFactor == 0 ? "" : " " + emu.fastFactor + "x");
            case "cheat" -> "Cheat";
            case "save" -> "Save";
            case "load" -> "Load";
            case "pause" -> emu.game == null || emu.running ? "❚❚ Pause" : "▶ Tiếp";
            case "back" -> "◁ −1F";
            case "next" -> "▷ +1F";
            case "macros" -> "☰";
            case "p1" -> "P1";
            case "p2" -> "P2";
            case "g" -> Notation.NAMES[index(Integer.numberOfTrailingZeros(b.mask))];
            default -> "";
        };
        text(c, label, x, y, 34, color);
    }

    private String videoLabel() {
        Video v = emu.video;
        if (v.active == Video.Mode.FRAMES) return "■ F" + v.frameCount;
        if (v.active == Video.Mode.NORMAL) {
            int s = v.liveFrames / 60;
            return String.format(Locale.ROOT, "■ %02d:%02d", s / 60, s % 60);
        }
        return "🎥 Video ▾";
    }

    private static int index(int id) {
        for (int i = 0; i < Notation.IDS.length; i++) if (Notation.IDS[i] == id) return i;
        return 0;
    }

    private void drawStick(Canvas c) {
        int hold = held[port] & DIRS, touch = stickMask();
        int m = touch != 0 ? touch : hold;
        p.setStyle(Paint.Style.FILL);
        p.setColor(BG);
        c.drawCircle(dpad.x, dpad.y, 196, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(hold != 0 ? 8 : 3);
        p.setColor(hold != 0 ? ORANGE : LINE);
        c.drawCircle(dpad.x, dpad.y, 196, p);
        p.setStrokeWidth(3);
        p.setColor(LINE);
        c.drawCircle(dpad.x, dpad.y, 150, p);
        text(c, "▲", dpad.x, dpad.y - 165, 50, (m & 16) != 0 ? ORANGE : DIM);
        text(c, "▼", dpad.x, dpad.y + 165, 50, (m & 32) != 0 ? ORANGE : DIM);
        text(c, "◀", dpad.x - 165, dpad.y, 50, (m & 64) != 0 ? ORANGE : DIM);
        text(c, "▶", dpad.x + 165, dpad.y, 50, (m & 128) != 0 ? ORANGE : DIM);
        float kx = ((m & 128) != 0 ? 60 : 0) - ((m & 64) != 0 ? 60 : 0);
        float ky = ((m & 32) != 0 ? 60 : 0) - ((m & 16) != 0 ? 60 : 0);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0xFF242938);
        c.drawCircle(dpad.x + kx, dpad.y + ky, 70, p);
        p.setColor(ORANGE);
        c.drawCircle(dpad.x + kx, dpad.y + ky, 28, p);
    }
}
