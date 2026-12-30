package com.psneo.tas;

import android.app.*;
import android.content.Intent;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.view.WindowManager;
import android.widget.Toast;
import java.io.*;
import java.nio.file.*;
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
        emu = new Emulator(this::toast);
        view = new PadView(this, emu);
        view.setFitsSystemWindows(true);
        setContentView(view);
        emu.onChange = view::postInvalidate;
        emu.start();
    }

    @Override
    protected void onPause() {
        super.onPause();
        view.releaseAll();
        emu.running = false;
        if (emu.game != null)
            emu.post(e -> { if (e.length > 0) save(file("movies", "autosave-" + emu.game + ".pstas"), false); });
    }

    void toast(String s) {
        runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_SHORT).show());
    }

    private File file(String dir, String name) {
        File d = new File(home, dir);
        d.mkdirs();
        return new File(d, name);
    }

    private boolean needStorage() {
        if (Environment.isExternalStorageManager()) return false;
        toast("Bật quyền \"Truy cập tất cả tệp\" rồi quay lại app");
        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:" + getPackageName())));
        return true;
    }

    private void browse(File dir, String title, List<String> ext, Consumer<File> done) {
        File[] all = dir.listFiles();
        List<File> files = new ArrayList<>();
        if (all != null)
            for (File f : all) {
                String n = f.getName().toLowerCase(Locale.ROOT);
                if (!n.startsWith(".") && (f.isDirectory() || ext.stream().anyMatch(n::endsWith))) files.add(f);
            }
        files.sort(Comparator.comparing((File f) -> !f.isDirectory()).thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        File root = Environment.getExternalStorageDirectory();
        boolean up = !dir.equals(root);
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

    boolean hasBios() { return new File(systemDir(), "scph5501.bin").length() == 512 * 1024; }

    void pickBios() {
        if (needStorage()) return;
        browse(Environment.getExternalStorageDirectory(), "Chọn file BIOS (512 KB)", List.of(".bin", ".rom"), f -> {
            if (f.length() != 512 * 1024) { toast("BIOS PS1 phải đúng 512 KB"); return; }
            try {
                // Cùng một BIOS cho cả 3 vùng để core luôn tìm thấy.
                for (String n : new String[]{"scph5500.bin", "scph5501.bin", "scph5502.bin"})
                    Files.copy(f.toPath(), new File(systemDir(), n).toPath(), StandardCopyOption.REPLACE_EXISTING);
                toast("Đã nạp BIOS");
            } catch (IOException ex) {
                toast("Lỗi: " + ex.getMessage());
            }
            view.invalidate();
        });
    }

    void pickGame() {
        if (needStorage()) return;
        if (!hasBios()) { toast("Chọn BIOS trước"); pickBios(); return; }
        browse(Environment.getExternalStorageDirectory(), "Chọn game (.cue / .chd / .pbp)",
                List.of(".cue", ".chd", ".pbp"), f -> {
                    String core = getApplicationInfo().nativeLibraryDir + "/libcore.so";
                    emu.load(core, f, systemDir().getPath());
                });
    }

    private void save(File target, boolean withState) {
        File tmp = new File(target.getPath() + ".tmp");
        try {
            try (OutputStream os = new FileOutputStream(tmp)) { emu.engine.write(os, withState); }
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ex) {
            tmp.delete();
            toast("Không lưu được: " + ex.getMessage());
        }
    }

    private void open(File source) {
        emu.post(e -> {
            emu.running = false;
            try (InputStream is = new FileInputStream(source)) { e.read(is); }
            emu.refresh();
        });
    }

    void saveSlot(int slot) {
        if (emu.game == null) return;
        emu.post(e -> {
            save(file("states", emu.game + "." + slot + ".pstas"), true);
            toast("Đã lưu slot " + slot);
        });
    }

    void loadSlot(int slot) {
        if (emu.game == null) return;
        File f = file("states", emu.game + "." + slot + ".pstas");
        if (f.exists()) open(f);
        else toast("Slot " + slot + " trống");
    }

    void chooseSlot(boolean saving, Consumer<Integer> done) {
        String[] names = new String[8];
        for (int i = 0; i < 8; i++)
            names[i] = "Slot " + (i + 1) + (emu.game != null && file("states", emu.game + "." + (i + 1) + ".pstas").exists() ? "  ●" : "");
        new AlertDialog.Builder(this).setTitle(saving ? "Lưu vào" : "Nạp từ")
                .setItems(names, (d, i) -> done.accept(i + 1)).show();
    }

    void menu() {
        String[] items = {"Lưu movie", "Mở movie", "Phát movie từ đầu", "Tốc độ", "Sửa macro", "Chọn game khác", "Đổi BIOS"};
        new AlertDialog.Builder(this).setTitle("Movie").setItems(items, (d, i) -> {
            boolean loaded = emu.game != null;
            if (i == 0 && loaded) {
                emu.post(e -> {
                    String n = emu.game + "-" + System.currentTimeMillis() / 1000 + ".pstas";
                    save(file("movies", n), false);
                    toast("Đã lưu " + n);
                });
            } else if (i == 1 && loaded) {
                if (!needStorage()) browse(file("movies", "x").getParentFile(), "Mở movie", List.of(".pstas"), this::open);
            } else if (i == 2 && loaded) {
                emu.post(e -> { e.replay(); emu.running = false; emu.refresh(); });
            } else if (i == 3) {
                int[] speeds = {100, 50, 25, 10};
                new AlertDialog.Builder(this).setItems(new String[]{"100%", "50%", "25%", "10%"},
                        (x, s) -> emu.speed = speeds[s]).show();
            } else if (i == 4) {
                new AlertDialog.Builder(this).setItems(new String[]{"Macro 1", "Macro 2", "Macro 3", "Macro 4"},
                        (x, m) -> editMacro(m)).show();
            } else if (i == 5) {
                pickGame();
            } else if (i == 6) {
                pickBios();
            }
        }).show();
    }

    void editMacro(int m) {
        boolean[] on = new boolean[PadView.NAMES.length];
        int old = view.macro(m);
        for (int i = 0; i < on.length; i++) on[i] = (old & (1 << PadView.IDS[i])) != 0;
        new AlertDialog.Builder(this).setTitle("Macro " + (m + 1))
                .setMultiChoiceItems(PadView.NAMES, on, (d, i, c) -> on[i] = c)
                .setPositiveButton("Lưu", (d, w) -> {
                    int mask = 0;
                    for (int i = 0; i < on.length; i++) if (on[i]) mask |= 1 << PadView.IDS[i];
                    view.setMacro(m, mask);
                }).show();
    }
}
