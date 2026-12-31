package com.psneo.tas;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.function.Consumer;

public class MainActivity extends Activity {
    private Emulator emu;
    private PadView view;
    private File home;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        home = new File(Environment.getExternalStorageDirectory(), "PSneoTAS");
        emu = new Emulator(getCacheDir(), this::toast);
        view = new PadView(this, emu);
        view.setFitsSystemWindows(true);
        setContentView(view);
        migrateBios();
        emu.onChange = view::postInvalidate;
        emu.onLoaded = f -> runOnUiThread(() -> remember(f));
        emu.start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        view.releaseAll();
        emu.post(emu::snapshot);
        emu.post(() -> {
            if (emu.running) emu.running = false;
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        scanBios(); // nhận file BIOS mới bỏ vào thư mục
        // Đang quay Normal thì nút Pause bị khóa, nên quay lại app là chạy tiếp luôn.
        emu.post(() -> {
            if (emu.video.active == Video.Mode.NORMAL) emu.running = true;
        });
    }

    void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    private boolean needStorage() {
        if (Environment.isExternalStorageManager()) return false;
        toast("Bật quyền \"Truy cập tất cả tệp\" rồi quay lại app");
        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName())));
        return true;
    }

    // ---------- Game và BIOS ----------

    private void browse(File dir, String title, List<String> ext, Consumer<File> done) {
        File[] all = dir.listFiles();
        List<File> files = new ArrayList<>();
        if (all != null)
            for (File f : all) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!n.startsWith(".") && (f.isDirectory() || ext.stream().anyMatch(n::endsWith))) files.add(f);
            }
        files.sort(Comparator.comparing((File f) -> !f.isDirectory()).thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        boolean up = !dir.equals(Environment.getExternalStorageDirectory());
        List<String> names = new ArrayList<>();
        if (up) names.add("⬆ ..");
        for (File f : files) names.add((f.isDirectory() ? "📁 " : "") + f.getName());
        new AlertDialog.Builder(this).setTitle(title + "\n" + dir.getName())
                .setItems(names.toArray(new String[0]), (d, i) -> {
                    if (up && i == 0) { browse(dir.getParentFile(), title, ext, done); return; }
                    File f = files.get(up ? i - 1 : i);
                    if (f.isDirectory()) browse(f, title, ext, done);
                    else done.accept(f);
                }).show();
    }

    private File systemDir() {
        File d = new File(getFilesDir(), "system");
        d.mkdirs();
        return d;
    }

    // Mỗi vùng giữ một BIOS riêng. Trước khi mở game, BIOS của game đó được chép vào chỗ core đọc.
    static final String REGIONS = "JUE";

    private File biosFile(char region) {
        File d = new File(getFilesDir(), "bios");
        d.mkdirs();
        return new File(d, region + ".bin");
    }

    private boolean hasBios(char region) { return biosFile(region).length() == 512 * 1024; }

    boolean hasBios() { return hasBios('J') || hasBios('U') || hasBios('E'); }

    String biosSummary() {
        StringBuilder b = new StringBuilder("BIOS:");
        for (char r : REGIONS.toCharArray()) b.append("  ").append(r).append(hasBios(r) ? " ✓" : " ✗");
        return b.toString();
    }

    /** Bản cũ chỉ lưu một BIOS: chuyển nó sang đúng ô vùng. */
    private void migrateBios() {
        File old = new File(systemDir(), "scph5501.bin");
        if (hasBios() || old.length() != 512 * 1024) return;
        try {
            char r = Region.ofBios(Files.readAllBytes(old.toPath()), "");
            if (r != 0) Files.copy(old.toPath(), biosFile(r).toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            toast("Hãy chọn thư mục BIOS");
        }
    }

    private File biosFolder() {
        String path = getSharedPreferences("bios", MODE_PRIVATE).getString("folder", null);
        return path == null ? null : new File(path);
    }

    /** Quét thư mục BIOS đã chọn, mỗi vùng lấy file đời mới nhất. Trả về số file không nhận ra vùng. */
    private int scanBios() {
        File dir = biosFolder();
        if (dir == null || !Environment.isExternalStorageManager()) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        Arrays.sort(files);
        Map<Character, byte[]> best = new HashMap<>();
        int unknown = 0;
        try {
            for (File f : files) {
                if (!f.isFile() || f.length() != 512 * 1024) continue;
                byte[] rom = Files.readAllBytes(f.toPath());
                char r = Region.ofBios(rom, f.getName());
                if (r == 0) unknown++;
                else if (!best.containsKey(r) || Region.biosVersion(rom) > Region.biosVersion(best.get(r))) best.put(r, rom);
            }
            for (char r : REGIONS.toCharArray()) {
                if (best.containsKey(r)) Files.write(biosFile(r).toPath(), best.get(r));
                else biosFile(r).delete();
            }
        } catch (IOException ex) {
            toast("Lỗi đọc BIOS: " + ex.getMessage());
        }
        view.invalidate();
        return unknown;
    }

    /** Chọn thư mục chứa BIOS, chỉ cần làm một lần. */
    void pickBios() {
        if (needStorage()) return;
        File start = biosFolder();
        browseFolder(start != null && start.isDirectory() ? start : Environment.getExternalStorageDirectory());
    }

    private void browseFolder(File dir) {
        File[] all = dir.listFiles();
        List<File> folders = new ArrayList<>();
        int found = 0;
        if (all != null)
            for (File f : all) {
                if (f.isDirectory() && !f.getName().startsWith(".")) folders.add(f);
                else if (f.length() == 512 * 1024) found++;
            }
        folders.sort(Comparator.comparing((File f) -> f.getName().toLowerCase(Locale.ROOT)));
        boolean up = !dir.equals(Environment.getExternalStorageDirectory());
        List<String> names = new ArrayList<>();
        if (up) names.add("⬆ ..");
        for (File f : folders) names.add("📁 " + f.getName());
        new AlertDialog.Builder(this)
                .setTitle("Thư mục BIOS: " + dir.getName() + "\n(" + found + " file 512 KB)")
                .setItems(names.toArray(new String[0]), (d, i) ->
                        browseFolder(up && i == 0 ? dir.getParentFile() : folders.get(up ? i - 1 : i)))
                .setPositiveButton("Chọn thư mục này", (d, w) -> {
                    getSharedPreferences("bios", MODE_PRIVATE).edit().putString("folder", dir.getPath()).apply();
                    int unknown = scanBios();
                    toast(biosSummary() + (unknown > 0 ? "\n" + unknown + " file không nhận ra vùng" : ""));
                })
                .setNegativeButton("Hủy", null).show();
    }

    void pickGame() {
        if (needStorage()) return;
        browse(Environment.getExternalStorageDirectory(), "Chọn game (.cue / .chd / .pbp)",
                List.of(".cue", ".chd", ".pbp"), this::openGame);
    }

    private File thumbFile(String game) {
        File d = new File(getFilesDir(), "thumbs");
        d.mkdirs();
        return new File(d, Integer.toHexString(game.hashCode()) + ".png");
    }

    File thumbnail(String game) { return thumbFile(game); }

    /** Đưa BIOS của cả 3 vùng cho core, core tự lấy đúng cái theo đĩa. */
    private void openGame(File f) {
        scanBios();
        char disc = Region.ofDisc(f);
        if (disc != 0 && !hasBios(disc)) {
            new AlertDialog.Builder(this)
                    .setMessage("Game này cần BIOS vùng " + disc + ". Hãy bỏ file vào thư mục BIOS rồi mở lại.")
                    .setPositiveButton("Chọn thư mục BIOS", (d, w) -> pickBios())
                    .setNegativeButton("Đóng", null).show();
            return;
        }
        String[] names = {"scph5500.bin", "scph5501.bin", "scph5502.bin"};
        try {
            for (int i = 0; i < 3; i++) {
                File target = new File(systemDir(), names[i]);
                char r = REGIONS.charAt(i);
                if (hasBios(r)) Files.copy(biosFile(r).toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                else target.delete();
            }
        } catch (IOException ex) {
            toast("Lỗi BIOS: " + ex.getMessage());
            return;
        }
        emu.load(getApplicationInfo().nativeLibraryDir + "/libcore.so", f, systemDir().getPath(), thumbFile(f.getPath()));
        emu.post(this::applyCheats);
    }

    // ---------- Thư viện game ----------

    static final int LIBRARY_SIZE = 10;

    /** Đường dẫn các game đã mở, mới nhất đứng đầu. */
    List<String> library() {
        List<String> list = new ArrayList<>();
        for (String s : getSharedPreferences("library", MODE_PRIVATE).getString("games", "").split("\n"))
            if (!s.isEmpty() && list.size() < LIBRARY_SIZE) list.add(s);
        return list;
    }

    private void saveLibrary(List<String> list) {
        getSharedPreferences("library", MODE_PRIVATE).edit().putString("games",
                String.join("\n", list.subList(0, Math.min(list.size(), LIBRARY_SIZE)))).apply();
        view.invalidate();
    }

    private void remember(File f) {
        List<String> list = library();
        list.remove(f.getPath());
        list.add(0, f.getPath());
        saveLibrary(list);
    }

    void playFromLibrary(String path) {
        if (needStorage()) return;
        File f = new File(path);
        if (!f.exists()) { toast("Không còn thấy file, hãy đè giữ để xóa rồi chọn lại"); return; }
        if (emu.game == null) openGame(f);
        else new AlertDialog.Builder(this).setMessage("Mở " + f.getName() + "? Phần chơi chưa Save sẽ mất.")
                .setPositiveButton("Mở", (d, w) -> openGame(f)).setNegativeButton("Hủy", null).show();
    }

    void removeFromLibrary(String path) {
        List<String> list = library();
        list.remove(path);
        saveLibrary(list);
        thumbFile(path).delete();
        toast("Đã xóa khỏi thư viện");
    }

    // ---------- Save slot ----------

    private File slotFile(int slot) {
        File d = new File(home, "states");
        d.mkdirs();
        return new File(d, emu.game + ".slot" + slot);
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(12), dp(8), dp(12), dp(8));
        return l;
    }

    void slots(boolean saving) {
        if (emu.game == null || needStorage()) return;
        boolean wasRunning = emu.running;
        emu.post(() -> emu.running = false); // tạm dừng khi hộp đang mở, không xóa lịch sử -1 Frame
        LinearLayout list = column();
        ScrollView scroll = new ScrollView(this);
        scroll.addView(list);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(saving ? "Lưu vào slot" : "Nạp từ slot")
                .setView(scroll).setNegativeButton("Đóng", null).create();
        SimpleDateFormat time = new SimpleDateFormat("dd/MM HH:mm:ss", Locale.ROOT);
        for (int i = 1; i <= 20; i++) {
            int slot = i;
            File f = slotFile(slot);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(6), 0, dp(6));
            ImageView thumb = new ImageView(this);
            thumb.setBackgroundColor(0xFF000000);
            TextView label = new TextView(this);
            label.setPadding(dp(12), 0, 0, 0);
            label.setText("Slot " + slot + "\nTrống");
            if (f.exists()) {
                try (DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(f)))) {
                    Pack.Shot s = TasEngine.readShot(in);
                    // Thu nhỏ để 20 ảnh không tốn nhiều RAM.
                    thumb.setImageBitmap(Bitmap.createScaledBitmap(
                            Bitmap.createBitmap(s.pixels(), s.w, s.h, Bitmap.Config.ARGB_8888), 160, 120, true));
                    thumb.setScaleType(ImageView.ScaleType.FIT_XY);
                    label.setText(String.format(Locale.ROOT, "Slot %d\n%.1f MB · %s",
                            slot, f.length() / 1048576.0, time.format(new Date(f.lastModified()))));
                } catch (IOException ex) {
                    label.setText("Slot " + slot + "\nFile lỗi");
                }
            }
            row.addView(thumb, new LinearLayout.LayoutParams(dp(96), dp(72)));
            row.addView(label);
            row.setOnClickListener(v -> {
                if (saving) emu.save(slot, f);
                else if (f.exists()) emu.loadSlot(slot, f);
                else { toast("Slot trống"); return; }
                dialog.dismiss();
            });
            list.addView(row);
        }
        // Chạy sau việc lưu/nạp đã xếp hàng.
        dialog.setOnDismissListener(d -> emu.post(() -> {
            if (wasRunning) {
                emu.engine.clearHistory();
                emu.running = true;
            }
        }));
        dialog.show();
    }

    // ---------- Rec và Log ----------

    void toggleRec() {
        if (emu.engine.recording) emu.startRec(false);
        else if (emu.engine.logSize > 0)
            new AlertDialog.Builder(this).setMessage("Ghi mới sẽ xóa " + emu.engine.logSize + " frame đã ghi.")
                    .setPositiveButton("Ghi mới", (d, w) -> emu.startRec(true))
                    .setNegativeButton("Hủy", null).show();
        else emu.startRec(true);
    }

    void showLog() {
        emu.post(() -> {
            int[] log = emu.engine.log();
            runOnUiThread(() -> logDialog(log));
        });
    }

    private android.widget.Button button(LinearLayout row, String text, Runnable action) {
        android.widget.Button b = new android.widget.Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        row.addView(b, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return b;
    }

    private void logDialog(int[] log) {
        LinearLayout root = column(), tabs = new LinearLayout(this), actions = new LinearLayout(this);
        TextView text = new TextView(this);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextIsSelectable(true);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        int[] port = {0};
        boolean[] merged = {true};
        Runnable show = () -> {
            // Giới hạn để hộp thoại không bị đơ; Copy vẫn lấy đủ.
            String s = Notation.text(log, port[0], merged[0]);
            text.setText(s.length() > 30000 ? s.substring(0, 30000) + "\n… (bấm Copy để lấy đủ)" : s);
            setTitleSafe(port[0]);
        };
        android.widget.Button[] mode = new android.widget.Button[1];
        button(tabs, "P1", () -> { port[0] = 0; show.run(); });
        button(tabs, "P2", () -> { port[0] = 1; show.run(); });
        mode[0] = button(tabs, "Từng frame", () -> {
            merged[0] = !merged[0];
            mode[0].setText(merged[0] ? "Từng frame" : "Gộp");
            show.run();
        });
        root.addView(tabs);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)));
        root.addView(actions);
        AlertDialog dialog = new AlertDialog.Builder(this).setView(root).create();
        logTitle = new TextView(this);
        root.addView(logTitle, 0);
        button(actions, "Copy", () -> {
            getSystemService(ClipboardManager.class)
                    .setPrimaryClip(ClipData.newPlainText("input", Notation.text(log, port[0], merged[0])));
            toast("Đã copy");
        });
        button(actions, "Phát lại", () -> { view.clearHold(); emu.replay(); dialog.dismiss(); });
        button(actions, "Ghi mới", () -> { emu.startRec(true); dialog.dismiss(); });
        button(actions, "Xóa", () -> { emu.post(emu.engine::clearLog); dialog.dismiss(); });
        logFrames = log.length;
        show.run();
        dialog.show();
    }

    private TextView logTitle;
    private int logFrames;

    private void setTitleSafe(int port) {
        if (logTitle != null) logTitle.setText("Log input P" + (port + 1) + " · " + logFrames + " frame");
    }

    // ---------- Macro ----------

    void macros() {
        new AlertDialog.Builder(this).setTitle("Sửa macro")
                .setItems(new String[]{"Macro 1", "Macro 2", "Macro 3", "Macro 4"}, (d, m) -> editMacro(m)).show();
    }

    void editMacro(int m) {
        int[] ids = {4, 5, 6, 7, 9, 8, 0, 1, 10, 12, 11, 13};
        String[] names = {"↑", "↓", "←", "→", "△", "○", "✕", "□", "L1", "L2", "R1", "R2"};
        boolean[] on = new boolean[ids.length];
        int old = view.macro(m);
        for (int i = 0; i < on.length; i++) on[i] = (old & (1 << ids[i])) != 0;
        new AlertDialog.Builder(this).setTitle("Macro " + (m + 1))
                .setMultiChoiceItems(names, on, (d, i, c) -> on[i] = c)
                .setPositiveButton("Lưu", (d, w) -> {
                    int mask = 0;
                    for (int i = 0; i < on.length; i++) if (on[i]) mask |= 1 << ids[i];
                    view.setMacro(m, mask);
                }).show();
    }

    // ---------- Tua nhanh và Cheat ----------

    void fastSpeed() {
        int[] factors = {2, 4, 0};
        new AlertDialog.Builder(this).setTitle("Tốc độ tua")
                .setItems(new String[]{"2x", "4x", "Nhanh hết mức"}, (d, i) -> {
                    emu.fastFactor = factors[i];
                    view.invalidate();
                }).show();
    }

    private List<Cheats.Cheat> loadCheats() {
        return Cheats.restore(getSharedPreferences("cheats", MODE_PRIVATE).getString(emu.game, ""));
    }

    private void saveCheats(List<Cheats.Cheat> list) {
        getSharedPreferences("cheats", MODE_PRIVATE).edit().putString(emu.game, Cheats.store(list)).apply();
        applyCheats();
    }

    private void applyCheats() {
        if (emu.game == null) return;
        List<int[][]> on = new ArrayList<>();
        for (Cheats.Cheat c : loadCheats()) if (c.on) on.add(c.lines);
        emu.cheats = on;
        view.postInvalidate();
    }

    void cheats() {
        if (emu.game == null) return;
        List<Cheats.Cheat> list = loadCheats();
        LinearLayout root = column(), rows = new LinearLayout(this), actions = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(rows);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(actions);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Cheat (GameShark)")
                .setView(root).setNegativeButton("Đóng", null).create();
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Chưa có cheat nào.");
            rows.addView(empty);
        }
        for (Cheats.Cheat c : list) {
            LinearLayout row = new LinearLayout(this);
            CheckBox box = new CheckBox(this);
            box.setText(c.name);
            box.setChecked(c.on);
            box.setOnCheckedChangeListener((v, on) -> { c.on = on; saveCheats(list); });
            row.addView(box, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            android.widget.Button edit = new android.widget.Button(this);
            edit.setText("Sửa");
            edit.setOnClickListener(v -> { dialog.dismiss(); editCheat(list, c); });
            row.addView(edit);
            rows.addView(row);
        }
        button(actions, "Thêm cheat", () -> { dialog.dismiss(); editCheat(list, null); });
        dialog.show();
    }

    private void editCheat(List<Cheats.Cheat> list, Cheats.Cheat old) {
        LinearLayout root = column();
        EditText name = new EditText(this), code = new EditText(this);
        name.setHint("Tên (ví dụ: Máu vô hạn)");
        name.setSingleLine();
        code.setHint("800XXXXX YYYY\nmỗi dòng một code");
        code.setTypeface(Typeface.MONOSPACE);
        code.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        code.setMinLines(4);
        if (old != null) {
            name.setText(old.name);
            code.setText(old.code);
        }
        root.addView(name);
        root.addView(code);
        AlertDialog.Builder b = new AlertDialog.Builder(this).setTitle(old == null ? "Thêm cheat" : "Sửa cheat")
                .setView(root).setPositiveButton("Lưu", null).setNegativeButton("Hủy", null);
        if (old != null) b.setNeutralButton("Xóa", (d, w) -> { list.remove(old); saveCheats(list); });
        AlertDialog dialog = b.create();
        dialog.show();
        // Code sai thì giữ hộp thoại lại để sửa.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                String title = name.getText().toString().trim();
                Cheats.Cheat c = new Cheats.Cheat(title.isEmpty() ? "Cheat " + (list.size() + 1) : title,
                        code.getText().toString(), true);
                if (old == null) list.add(c);
                else list.set(list.indexOf(old), c);
                saveCheats(list);
                dialog.dismiss();
            } catch (IllegalArgumentException ex) {
                toast(ex.getMessage());
            }
        });
    }

    // ---------- Video ----------

    void videoButton() {
        Video v = emu.video;
        if (v.active != Video.Mode.NONE) {
            emu.always(() -> {
                v.stop();
                runOnUiThread(this::videoResult);
            });
            return;
        }
        if (emu.game == null) { videoResult(); return; }
        List<String> items = new ArrayList<>(List.of("Normal", "Frames"));
        if (v.kept != Video.Mode.NONE) items.add("Mở bản quay tạm");
        new AlertDialog.Builder(this).setTitle("Video").setItems(items.toArray(new String[0]), (d, i) -> {
            if (i == 2) videoResult();
            else emu.startVideo(i == 0 ? Video.Mode.NORMAL : Video.Mode.FRAMES);
        }).show();
    }

    private File movieFile(String ext) {
        File d = new File(Environment.getExternalStorageDirectory(), "Movies/PSneoTAS");
        d.mkdirs();
        return new File(d, "psneo-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ext);
    }

    private void scan(File f) {
        MediaScannerConnection.scanFile(this, new String[]{f.getPath()}, null, null);
        toast("Đã lưu vào Movies/PSneoTAS/" + f.getName());
    }

    private void videoResult() {
        Video v = emu.video;
        Video.Mode mode = v.kept;
        if (mode == Video.Mode.NONE || isFinishing()) return;
        LinearLayout root = column(), main = new LinearLayout(this), temp = new LinearLayout(this);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(mode == Video.Mode.NORMAL ? "Xem trước video" : "Xuất Video")
                .setView(root).setNegativeButton("Đóng", null).create();
        if (mode == Video.Mode.NORMAL) {
            VideoView player = new VideoView(this);
            player.setVideoPath(v.liveFile.getPath());
            MediaController controls = new MediaController(this);
            controls.setAnchorView(player);
            player.setMediaController(controls);
            player.setOnPreparedListener(mp -> player.start());
            root.addView(player, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(240)));
            button(main, "Tải về", () -> {
                if (needStorage()) return;
                File out = movieFile(".mp4");
                try {
                    Files.copy(v.liveFile.toPath(), out.toPath());
                    scan(out);
                } catch (IOException ex) {
                    toast("Lỗi: " + ex.getMessage());
                }
            });
        } else {
            TextView info = new TextView(this);
            info.setText(v.frameCount + " frame. Phóng nét (nearest):");
            root.addView(info);
            RadioGroup scales = new RadioGroup(this);
            scales.setOrientation(RadioGroup.HORIZONTAL);
            for (int i = 1; i <= 3; i++) {
                RadioButton r = new RadioButton(this);
                r.setId(i);
                r.setText(i + "x   ");
                scales.addView(r);
            }
            scales.check(2);
            root.addView(scales);
            button(main, "Xuất MP4", () -> export(".mp4", scales.getCheckedRadioButtonId()));
            button(main, "Xuất GIF", () -> export(".gif", scales.getCheckedRadioButtonId()));
        }
        button(temp, "Quay mới", () -> { dialog.dismiss(); emu.startVideo(mode); });
        button(temp, "Xóa", () -> { dialog.dismiss(); emu.always(v::discard); });
        root.addView(main);
        root.addView(temp);
        dialog.show();
    }

    private void export(String ext, int scale) {
        if (needStorage()) return;
        ProgressDialog wait = new ProgressDialog(this);
        wait.setMessage("Đang xuất...");
        wait.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        wait.setCancelable(false);
        wait.show();
        File out = movieFile(ext);
        // Xuất trên luồng giả lập: game tạm đứng, bản tạm không bị sửa giữa chừng.
        emu.always(() -> {
            boolean ok = false;
            try {
                if (ext.equals(".gif")) emu.video.exportGif(out, scale, n -> runOnUiThread(() -> wait.setProgress(n)));
                else emu.video.exportMp4(out, scale, n -> runOnUiThread(() -> wait.setProgress(n)));
                ok = true;
            } finally {
                boolean done = ok;
                if (!done) out.delete();
                runOnUiThread(() -> {
                    wait.dismiss();
                    if (done) scan(out);
                });
            }
        });
    }
}
