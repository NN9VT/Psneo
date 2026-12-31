package com.psneo.tas;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import java.util.*;

/** Toàn bộ giao diện, vẽ trên khung thiết kế 1080 x 1960. */
final class PadView extends View {
    static final String[] NAMES = {"△", "○", "✕", "□", "L1", "L2", "R1", "R2", "↑", "↓", "←", "→", "SELECT", "START"};
    static final int[] IDS = {9, 8, 0, 1, 10, 12, 11, 13, 4, 5, 6, 7, 2, 3};

    private static final int BG = 0xFF0E1015, CARD = 0xFF171A22, LINE = 0xFF343946,
            TEXT = 0xFFE2E6EE, DIM = 0xFF8D98AC, ORANGE = 0xFFFF6A00, GREEN = 0xFF10C98F;

    private static final class Button {
        final RectF r;
        final String key;
        final int mask;
        Button(String key, int mask, float l, float t, float rr, float b) {
            this.key = key; this.mask = mask; r = new RectF(l, t, rr, b);
        }
    }

    private final MainActivity app;
    private final Emulator emu;
    private final SharedPreferences prefs;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), bmp = new Paint();
    private final List<Button> buttons = new ArrayList<>();
    private final Map<Integer, Button> down = new HashMap<>();   // ngón tay -> nút
    private final Map<Integer, PointF> stick = new HashMap<>();  // ngón tay trên D-pad
    private final PointF dpad = new PointF(256, 1640);
    private final int[] held = new int[2];
    private int port, slot = 1;
    private boolean latch, longDone;
    private float scale = 1, ox, oy;
    private Runnable repeat;

    PadView(MainActivity app, Emulator emu) {
        super(app);
        this.app = app;
        this.emu = emu;
        prefs = app.getSharedPreferences("pad", Context.MODE_PRIVATE);
        add("filter", 0, 39, 140, 142, 243);
        add("sound", 0, 155, 140, 258, 243);
        add("reset", 0, 271, 140, 457, 243);
        add("rec", 0, 470, 140, 621, 243);
        add("menu", 0, 800, 140, 1041, 243);
        add("save", 0, 29, 1053, 187, 1155);
        add("load", 0, 200, 1053, 359, 1155);
        add("pause", 0, 372, 1053, 559, 1155);
        add("back", 0, 572, 1053, 801, 1155);
        add("next", 0, 813, 1053, 1052, 1155);
        add("latch", 0, 58, 1203, 154, 1311);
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
        update();
    }

    private int dpadMask() {
        int m = 0;
        for (PointF f : stick.values()) {
            float dx = f.x - dpad.x, dy = f.y - dpad.y;
            float d = (float) Math.hypot(dx, dy);
            if (d < 50) continue;
            // Mỗi hướng chiếm cung 135 độ, phần chồng nhau là đi chéo.
            if (dy / d < -0.383f) m |= 1 << 4;
            if (dy / d > 0.383f) m |= 1 << 5;
            if (dx / d < -0.383f) m |= 1 << 6;
            if (dx / d > 0.383f) m |= 1 << 7;
        }
        return m;
    }

    private void update() {
        int[] now = {held[0], held[1]};
        if (!latch) {
            now[port] |= dpadMask();
            for (Button b : down.values()) now[port] |= b.mask;
        }
        emu.liveInput = now[0] | (now[1] << 16);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        int top = getPaddingTop(), bottom = getPaddingBottom();
        scale = Math.min(w / 1080f, (h - top - bottom) / 1960f);
        ox = (w - 1080 * scale) / 2;
        oy = top;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int action = e.getActionMasked(), i = e.getActionIndex(), id = e.getPointerId(i);
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            press(id, (e.getX(i) - ox) / scale, (e.getY(i) - oy) / scale);
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int k = 0; k < e.getPointerCount(); k++) {
                PointF f = stick.get(e.getPointerId(k));
                if (f != null) f.set((e.getX(k) - ox) / scale, (e.getY(k) - oy) / scale);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            stick.remove(id);
            Button b = down.remove(id);
            if (b != null) release(b);
        } else if (action == MotionEvent.ACTION_CANCEL) {
            releaseAll();
        }
        update();
        return true;
    }

    private void press(int id, float x, float y) {
        if (Math.hypot(x - dpad.x, y - dpad.y) <= 210) {
            stick.put(id, new PointF(x, y));
            if (latch) held[port] ^= dpadMask();
            return;
        }
        if (new RectF(30, 268, 1052, 1032).contains(x, y) && emu.game == null) {
            if (y > 700 && y < 800) app.pickBios();
            else app.pickGame();
            return;
        }
        for (Button b : buttons) {
            if (!b.r.contains(x, y)) continue;
            down.put(id, b);
            boolean macro = b.key.startsWith("m") && b.key.length() == 2;
            if (b.mask != 0) {
                if (latch) held[port] ^= b.mask;
            } else if (macro) {
                int m = b.key.charAt(1) - '0';
                if (macro(m) == 0) { down.remove(id); app.editMacro(m); }
                else {
                    // Macro được tính như đang đè tổ hợp nút.
                    Button combo = new Button(b.key, macro(m), b.r.left, b.r.top, b.r.right, b.r.bottom);
                    down.put(id, combo);
                    if (latch) held[port] ^= combo.mask;
                }
            } else if (b.key.equals("next") || b.key.equals("back")) {
                update();
                startRepeat(b.key.equals("next"));
            } else if (b.key.equals("save") || b.key.equals("load")) {
                longDone = false;
                startLong(b.key.equals("save"));
            }
            return;
        }
    }

    private void startRepeat(boolean forward) {
        stopRepeat();
        repeat = new Runnable() {
            boolean first = true;
            public void run() {
                if (forward) emu.stepOnce();
                else emu.stepBack();
                postDelayed(this, first ? 400 : forward ? 100 : 300);
                first = false;
            }
        };
        repeat.run();
    }

    private void startLong(boolean saving) {
        stopRepeat();
        repeat = () -> {
            longDone = true;
            app.chooseSlot(saving, s -> {
                slot = s;
                if (saving) app.saveSlot(s);
                else app.loadSlot(s);
                invalidate();
            });
        };
        postDelayed(repeat, 500);
    }

    private void stopRepeat() {
        if (repeat != null) removeCallbacks(repeat);
        repeat = null;
    }

    private void release(Button b) {
        switch (b.key) {
            case "next", "back" -> stopRepeat();
            case "save" -> { stopRepeat(); if (!longDone) app.saveSlot(slot); }
            case "load" -> { stopRepeat(); if (!longDone) app.loadSlot(slot); }
            case "pause" -> emu.post(e -> { emu.running = !emu.running; emu.refresh(); });
            case "reset" -> emu.post(e -> { e.replay(); emu.running = false; emu.refresh(); });
            case "rec" -> emu.post(e -> {
                if (e.playing) e.playing = false;
                else e.replay();
                emu.running = false;
                emu.refresh();
            });
            case "filter" -> bmp.setFilterBitmap(!bmp.isFilterBitmap());
            case "sound" -> emu.sound = !emu.sound;
            case "menu" -> app.menu();
            case "latch" -> {
                latch = !latch;
                if (!latch) held[0] = held[1] = 0;
            }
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
        c.translate(ox, oy);
        c.scale(scale, scale);
        TasEngine t = emu.engine;

        text(c, "PSneo TAS · Beetle PSX", 540, 40, 36, DIM);
        String status = emu.game == null ? "Chưa nạp game"
                : "Frame " + t.frame + "/" + t.length + " · RR " + t.rerecords + " · "
                + (t.playing ? "PHÁT" : "GHI") + " · " + emu.speed + "%" + (emu.running ? " · " + emu.measured + " fps" : "");
        text(c, status, 540, 95, 36, GREEN);

        box(c, new RectF(30, 268, 1052, 1032), 0xFF07080B, LINE, 40);
        if (emu.videoW > 0) {
            synchronized (emu.screen) {
                c.drawBitmap(emu.screen, new Rect(0, 0, emu.videoW, emu.videoH), new RectF(31, 267, 1051, 1032), bmp);
            }
        } else {
            text(c, "Nạp game và BIOS", 540, 520, 46, TEXT);
            box(c, new RectF(350, 590, 730, 690), ORANGE, ORANGE, 30);
            text(c, "Chọn game", 540, 640, 42, BG);
            text(c, app.hasBios() ? "✓ BIOS sẵn sàng" : "Chạm vào đây để chọn BIOS", 540, 750, 36, app.hasBios() ? GREEN : DIM);
        }

        box(c, new RectF(30, 1174, 1052, 1860), CARD, LINE, 40);
        for (Button b : buttons) draw(c, b);
        drawStick(c);
    }

    private void draw(Canvas c, Button b) {
        boolean pressed = down.values().stream().anyMatch(d -> d.r.equals(b.r))
                || (b.mask != 0 && (held[port] & b.mask) != 0);
        float x = b.r.centerX(), y = b.r.centerY();
        if (b.key.equals("c")) {
            int id = Integer.numberOfTrailingZeros(b.mask);
            int color = id == 9 ? GREEN : id == 8 ? 0xFFE0365F : id == 0 ? 0xFF1C8FD6 : 0xFFD6609F;
            p.setStyle(Paint.Style.FILL);
            p.setColor(pressed ? color : CARD);
            c.drawCircle(x, y, 66, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(6);
            p.setColor(color);
            c.drawCircle(x, y, 66, p);
            text(c, id == 9 ? "△" : id == 8 ? "○" : id == 0 ? "✕" : "□", x, y, 60, pressed ? BG : color);
            return;
        }
        boolean on = pressed || (b.key.equals("p1") && port == 0) || (b.key.equals("p2") && port == 1)
                || (b.key.equals("latch") && latch);
        int fill = on ? ORANGE : b.key.equals("next") ? 0xFF7A3A10 : b.key.equals("back") ? 0xFF2F5C6E : CARD;
        box(c, b.r, fill, on ? ORANGE : LINE, 24);
        int color = on ? BG : TEXT;
        String label = switch (b.key) {
            case "filter" -> "TV";
            case "sound" -> emu.sound ? "🔊" : "🔇";
            case "reset" -> "⟳ Reset";
            case "rec" -> emu.engine.playing ? "▶ Play" : "● Rec";
            case "menu" -> "Movie ▾";
            case "save" -> "Save " + slot;
            case "load" -> "Load " + slot;
            case "pause" -> emu.running ? "❚❚ Pause" : "▶ Chạy";
            case "back" -> "◁ −1 Frame";
            case "next" -> "▷ +1 Frame";
            case "latch" -> "GIỮ";
            case "p1" -> "P1";
            case "p2" -> "P2";
            case "g" -> NAMES[index(Integer.numberOfTrailingZeros(b.mask))];
            default -> "";
        };
        if (b.key.startsWith("m") && b.key.length() == 2) {
            int m = b.key.charAt(1) - '0', mask = macro(m);
            StringJoiner j = new StringJoiner("+");
            for (int i = 0; i < IDS.length; i++) if ((mask & (1 << IDS[i])) != 0) j.add(NAMES[i]);
            text(c, String.valueOf(m + 1), x, y - 22, 38, color);
            text(c, mask == 0 ? "Trống" : j.toString(), x, y + 25, 30, on ? BG : DIM);
        } else {
            text(c, label, x, y, 34, color);
        }
    }

    private static int index(int id) {
        for (int i = 0; i < IDS.length; i++) if (IDS[i] == id) return i;
        return 0;
    }

    private void drawStick(Canvas c) {
        int m = dpadMask() | (held[port] & 0xF0);
        p.setStyle(Paint.Style.FILL);
        p.setColor(BG);
        c.drawCircle(dpad.x, dpad.y, 196, p);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(3);
        p.setColor(LINE);
        c.drawCircle(dpad.x, dpad.y, 196, p);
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
