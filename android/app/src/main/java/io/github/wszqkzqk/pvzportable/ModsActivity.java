package io.github.wszqkzqk.pvzportable;

import android.app.ActivityManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;

import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Home screen: base game, installed mods, import and export. */
public class ModsActivity extends AppCompatActivity {
    private static final String TAG = "PvZMods";

    private File root;
    private LinearLayout list;
    private ProgressBar progress;
    private File exporting;
    private boolean busy;

    private final ActivityResultLauncher<String[]> modPicker =
        registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
            if (uri != null) importMod(uri);
        });

    private final ActivityResultLauncher<String[]> originalsPicker =
        registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
            if (!uris.isEmpty()) importOriginals(uris);
        });

    private final ActivityResultLauncher<String> exporter =
        registerForActivityResult(new ActivityResultContracts.CreateDocument("application/zip"), uri -> {
            if (uri != null && exporting != null) export(exporting, uri);
        });

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        root = getExternalFilesDir(null);
        if (state != null && state.getString("exporting") != null) exporting = new File(state.getString("exporting"));

        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        list.setPadding(pad, pad, pad, pad);
        scroll.addView(list);
        setContentView(scroll);
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (exporting != null) out.putString("exporting", exporting.getPath());
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!busy) refresh();
    }

    private void refresh() {
        list.removeAllViews();
        progress = new ProgressBar(this);
        progress.setVisibility(View.GONE);
        list.addView(progress);
        boolean ready = new File(root, "main.pak").isFile() && new File(root, "properties").isDirectory();

        button("Game data and saves", v -> startActivity(new Intent(this, ResourceImportActivity.class)));
        if (!ready) {
            label("Start by importing main.pak and properties/ from your own copy of the game.");
            return;
        }
        String[] originals = new File(root, "base_win").list();
        button("Add original .exe / .dll files (" + (originals == null ? 0 : originals.length) + ")",
            v -> originalsPicker.launch(new String[]{"*/*"}));
        button("Install mod (ZIP, 7z, RAR, pak or patch)", v -> modPicker.launch(new String[]{"*/*"}));
        button("Play unmodded game", v -> play(null));

        File[] mods = new File(root, "mods").listFiles(File::isDirectory);
        if (mods == null) return;
        Arrays.sort(mods);
        for (File mod : mods) {
            Properties info = readInfo(mod);
            if (info == null) continue;
            String kind = "true".equals(info.getProperty("needsWindows")) ? "  [needs Windows emulator]" : "";
            button(info.getProperty("name", mod.getName()) + kind, v -> showMod(mod, info));
        }
    }

    private void showMod(File mod, Properties info) {
        boolean windows = "true".equals(info.getProperty("needsWindows"));
        boolean data = "true".equals(info.getProperty("hasData"));
        List<String> actions = new ArrayList<>();
        if (!windows) actions.add("Play");
        if (windows && data) actions.add("Play data only (code changes missing)");
        if (windows) actions.add("Export for Windows emulator");
        if (new File(mod, "save").isDirectory()) actions.add("Back up saves");
        actions.add("Details");
        actions.add("Delete");
        new AlertDialog.Builder(this)
            .setTitle(info.getProperty("name"))
            .setItems(actions.toArray(new String[0]), (d, i) -> {
                String a = actions.get(i);
                if (a.startsWith("Play")) {
                    play(mod.getName());
                } else if (a.equals("Back up saves")) {
                    exporting = new File(mod, "save/userdata");
                    exporter.launch(mod.getName() + "-saves.zip");
                } else if (a.startsWith("Export")) {
                    exporting = new File(mod, "windows");
                    exporter.launch(mod.getName() + "-windows.zip");
                } else if (a.equals("Details")) {
                    String notes = info.getProperty("notes", "");
                    message(notes.isEmpty() ? "No notes." : notes);
                } else {
                    new AlertDialog.Builder(this)
                        .setMessage("Delete this mod and its saves?")
                        .setPositiveButton("Delete", (x, y) -> run(() -> { ModImporter.delete(mod); return null; }))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                }
            })
            .show();
    }

    private void play(String profile) {
        // The native engine can only start once per process, so stop any earlier game first.
        ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
        List<ActivityManager.RunningAppProcessInfo> running = am.getRunningAppProcesses();
        if (running != null) {
            for (ActivityManager.RunningAppProcessInfo p : running) {
                if (p.processName.endsWith(":game")) Process.killProcess(p.pid);
            }
        }
        Intent intent = new Intent(this, PvZPortableActivity.class);
        if (profile != null) intent.putExtra(PvZPortableActivity.EXTRA_PROFILE, profile);
        startActivity(intent);
    }

    private void importMod(Uri uri) {
        DocumentFile doc = DocumentFile.fromSingleUri(this, uri);
        String file = doc != null && doc.getName() != null ? doc.getName() : "mod.zip";
        String name = file.replaceAll("(?i)\\.(zip|7z|rar|pak|xdelta|vcdiff|xd3)$", "");
        String id = name.replaceAll("[^A-Za-z0-9._-]", "_") + "-" + System.currentTimeMillis();
        File mod = new File(new File(root, "mods"), id);
        run(() -> {
            File download = new File(getCacheDir(), "mod-import");
            try {
                try (InputStream is = getContentResolver().openInputStream(uri);
                     OutputStream os = new FileOutputStream(download)) {
                    copy(is, os);
                }
                ModImporter importer = new ModImporter(root, new File(root, "base_win"), new XDelta());
                ModImporter.Result r = importer.build(download, file, mod);
                Properties info = new Properties();
                info.setProperty("name", name);
                info.setProperty("needsWindows", String.valueOf(r.needsWindows));
                info.setProperty("hasData", String.valueOf(r.hasData));
                info.setProperty("notes", String.join("\n", r.notes));
                try (OutputStream os = new FileOutputStream(new File(mod, "info.properties"))) {
                    info.store(os, null);
                }
            } catch (Throwable t) {
                ModImporter.delete(mod);
                throw t;
            } finally {
                download.delete();
            }
            return "Installed " + name;
        });
    }

    private void importOriginals(List<Uri> uris) {
        run(() -> {
            int added = 0;
            for (Uri uri : uris) {
                DocumentFile doc = DocumentFile.fromSingleUri(this, uri);
                String name = doc == null ? null : doc.getName();
                if (name == null || name.contains("/") || !name.toLowerCase(Locale.ROOT).matches(".*\\.(exe|dll)")) continue;
                File out = new File(new File(root, "base_win"), name);
                out.getParentFile().mkdirs();
                try (InputStream is = getContentResolver().openInputStream(uri);
                     OutputStream os = new FileOutputStream(out)) {
                    copy(is, os);
                }
                added++;
            }
            return "Added " + added + " file(s)";
        });
    }

    private void export(File folder, Uri uri) {
        run(() -> {
            try (OutputStream os = getContentResolver().openOutputStream(uri, "wt");
                 ZipOutputStream zip = new ZipOutputStream(os)) {
                zipFolder(zip, folder, "");
            }
            return "Exported " + uri.getLastPathSegment();
        });
    }

    private static void zipFolder(ZipOutputStream zip, File dir, String prefix) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) throw new IOException("Nothing to export");
        for (File f : files) {
            if (f.isDirectory()) {
                zipFolder(zip, f, prefix + f.getName() + "/");
            } else {
                zip.putNextEntry(new ZipEntry(prefix + f.getName()));
                try (InputStream is = new FileInputStream(f)) {
                    copy(is, zip);
                }
                zip.closeEntry();
            }
        }
    }

    private static void copy(InputStream is, OutputStream os) throws IOException {
        byte[] buf = new byte[65536];
        int n;
        while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
    }

    private interface Job {
        String run() throws Throwable;
    }

    private void run(Job job) {
        busy = true;
        for (int i = 0; i < list.getChildCount(); i++) list.getChildAt(i).setEnabled(false);
        progress.setVisibility(View.VISIBLE);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String result;
            try {
                result = job.run();
            } catch (Throwable t) {
                Log.e(TAG, "Operation failed", t);
                result = "Failed: " + t.getMessage();
            }
            String text = result;
            runOnUiThread(() -> {
                busy = false;
                if (isDestroyed()) return;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                refresh();
                if (text != null) message(text);
            });
        }).start();
    }

    private static Properties readInfo(File mod) {
        Properties info = new Properties();
        try (InputStream is = new FileInputStream(new File(mod, "info.properties"))) {
            info.load(is);
        } catch (IOException e) {
            return null;
        }
        return info;
    }

    private void message(String text) {
        new AlertDialog.Builder(this).setMessage(text).setPositiveButton(android.R.string.ok, null).show();
    }

    private void label(String text) {
        TextView view = new TextView(this);
        view.setText(text);
        list.addView(view);
    }

    private void button(String text, View.OnClickListener action) {
        Button view = new Button(this);
        view.setText(text);
        view.setAllCaps(false);
        view.setOnClickListener(action);
        list.addView(view);
    }
}
