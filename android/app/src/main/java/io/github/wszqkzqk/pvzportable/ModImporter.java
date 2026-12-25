package io.github.wszqkzqk.pvzportable;

import java.io.*;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Turns a mod ZIP into a profile directory:
 *   game/     main.pak + properties/ for the native engine
 *   windows/  complete folder for a Windows emulator (only for exe/dll mods)
 */
final class ModImporter {
    interface Patcher {
        void patch(File source, File patch, File out) throws IOException;
    }

    static final class Result {
        boolean needsWindows;
        boolean hasData;
        final List<String> notes = new ArrayList<>();
    }

    private static final List<String> ASSET_DIRS = Arrays.asList(
        "properties", "images", "reanim", "particles", "sounds", "data", "compiled");
    private static final long MAX_UNPACKED = 2L << 30;

    private final File baseGame;     // vanilla main.pak + properties/
    private final File baseWindows;  // user's original .exe / .dll files (may not exist)
    private final Patcher patcher;

    ModImporter(File baseGame, File baseWindows, Patcher patcher) {
        this.baseGame = baseGame;
        this.baseWindows = baseWindows;
        this.patcher = patcher;
    }

    Result build(InputStream zip, File profile) throws IOException {
        File staging = new File(profile, "staging");
        File work = new File(profile, "windows");
        unzip(zip, staging);
        File root = findRoot(staging);

        Map<String, File> modFiles = new TreeMap<>();
        walk(root, "", modFiles);
        List<String> patches = new ArrayList<>();
        for (String p : modFiles.keySet()) {
            String l = p.toLowerCase(Locale.ROOT);
            if (l.endsWith(".xdelta") || l.endsWith(".vcdiff") || l.endsWith(".xd3")) patches.add(p);
        }

        File basePak = new File(baseGame, "main.pak");
        copy(basePak, new File(work, "main.pak"));
        copyTree(new File(baseGame, "properties"), new File(work, "properties"));
        List<File> targets = new ArrayList<>();
        File[] win = baseWindows.listFiles();
        if (win != null) {
            for (File f : win) {
                copy(f, new File(work, f.getName()));
                targets.add(f);
            }
        }
        targets.add(basePak);

        Result result = new Result();
        applyPatches(patches, modFiles, targets, work, result);

        for (Map.Entry<String, File> e : modFiles.entrySet()) {
            if (patches.contains(e.getKey())) continue;
            String l = e.getKey().toLowerCase(Locale.ROOT);
            if (l.endsWith(".exe") || l.endsWith(".dll") || l.endsWith(".asi")) result.needsWindows = true;
            copy(e.getValue(), resolveIgnoringCase(work, e.getKey()));
        }

        buildNative(basePak, work, modFiles, new File(profile, "game"), result);

        delete(staging);
        if (!result.needsWindows) delete(work);
        return result;
    }

    /** Tries every patch against every original file; xdelta checksums reject wrong pairs. */
    private void applyPatches(List<String> patches, Map<String, File> modFiles, List<File> targets,
                              File work, Result result) throws IOException {
        if (patches.isEmpty()) return;
        Set<File> done = new HashSet<>();
        String lastError = "";
        for (String name : patches) {
            for (File target : targets) {
                if (done.contains(target)) continue;
                File out = new File(work, target.getName() + ".patched");
                try {
                    patcher.patch(target, modFiles.get(name), out);
                } catch (IOException e) {
                    lastError = e.getMessage();
                    out.delete();
                    continue;
                }
                File dest = new File(work, target.getName());
                if ((dest.exists() && !dest.delete()) || !out.renameTo(dest)) throw new IOException("Could not save " + dest.getName());
                done.add(target);
                if (target.getName().toLowerCase(Locale.ROOT).endsWith(".exe")) result.needsWindows = true;
                result.notes.add("Applied " + name + " to " + target.getName());
                break;
            }
        }
        if (done.isEmpty()) {
            throw new IOException("No patch matched your original files (" + lastError + "). "
                + "Add the exact, unmodified .exe the mod asks for (Original, GOTY/Steam or EA).");
        }
    }

    /** Merges everything the native engine can use into game/. */
    private void buildNative(File basePak, File work, Map<String, File> modFiles, File game, Result result)
            throws IOException {
        File workPak = new File(work, "main.pak");
        if (!game.isDirectory() && !game.mkdirs()) throw new IOException("Cannot create " + game);
        copyTree(new File(work, "properties"), new File(game, "properties"));

        try (PakFile pak = new PakFile(workPak); PakFile base = new PakFile(basePak)) {
            for (Map.Entry<String, File> e : modFiles.entrySet()) {
                String[] parts = e.getKey().split("/");
                String top = parts[0].toLowerCase(Locale.ROOT);
                if (parts.length > 1 && ASSET_DIRS.contains(top)) {
                    // The engine prefers pak entries over loose files, so overlays go into the pak.
                    if (!top.equals("properties") || pak.entries.containsKey(PakFile.key(e.getKey()))) {
                        pak.put(e.getKey(), e.getValue());
                    }
                }
            }

            int changed = 0, compiledOnly = 0;
            for (Map.Entry<String, PakFile.Entry> e : pak.entries.entrySet()) {
                PakFile.Entry old = base.entries.get(e.getKey());
                if (old != null && old.size == e.getValue().size && base.crc(old) == pak.crc(e.getValue())) continue;
                changed++;
                String k = e.getKey();
                if (k.startsWith("compiled/") && k.endsWith(".compiled")) {
                    String source = k.substring("compiled/".length(), k.length() - ".compiled".length());
                    PakFile.Entry now = pak.entries.get(source), was = base.entries.get(source);
                    if (now == null || (was != null && was.size == now.size && base.crc(was) == pak.crc(now))) compiledOnly++;
                }
            }
            for (String p : modFiles.keySet()) {
                if (p.toLowerCase(Locale.ROOT).startsWith("properties/")) changed++;
            }
            result.hasData = changed > 0;
            if (compiledOnly > 0) {
                result.notes.add(compiledOnly + " animation/particle change(s) exist only in compiled form "
                    + "and will not show in the native engine.");
            }
            pak.write(new File(game, "main.pak"));
        }
    }

    static void unzip(InputStream zip, File dest) throws IOException {
        String prefix = dest.getCanonicalPath() + File.separator;
        long total = 0;
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(zip)) {
            ZipEntry entry;
            byte[] buf = new byte[65536];
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                File out = new File(dest, entry.getName().replace('\\', '/'));
                if (!out.getCanonicalPath().startsWith(prefix)) throw new IOException("Unsafe path in ZIP");
                File parent = out.getParentFile();
                if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = zis.read(buf)) > 0) {
                        total += n;
                        if (total > MAX_UNPACKED) throw new IOException("ZIP is too large");
                        os.write(buf, 0, n);
                    }
                }
                count++;
            }
        }
        if (count == 0) throw new IOException("Empty or unsupported archive (only ZIP is supported)");
    }

    /** Skips wrapper folders such as "MyMod v2/". */
    private static File findRoot(File dir) {
        while (true) {
            File[] c = dir.listFiles();
            if (c == null || c.length != 1 || !c[0].isDirectory()
                    || ASSET_DIRS.contains(c[0].getName().toLowerCase(Locale.ROOT))) return dir;
            dir = c[0];
        }
    }

    private static void walk(File dir, String prefix, Map<String, File> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) walk(f, prefix + f.getName() + "/", out);
            else out.put(prefix + f.getName(), f);
        }
    }

    /** Windows mods assume case-insensitive names, so reuse whatever case already exists. */
    private static File resolveIgnoringCase(File root, String path) {
        File current = root;
        for (String part : path.split("/")) {
            File next = new File(current, part);
            String[] names = current.list();
            if (names != null) {
                for (String n : names) {
                    if (n.equalsIgnoreCase(part)) {
                        next = new File(current, n);
                        break;
                    }
                }
            }
            current = next;
        }
        return current;
    }

    static void copy(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
        try (InputStream is = new FileInputStream(from); OutputStream os = new FileOutputStream(to)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private static void copyTree(File from, File to) throws IOException {
        Map<String, File> files = new TreeMap<>();
        walk(from, "", files);
        for (Map.Entry<String, File> e : files.entrySet()) copy(e.getValue(), new File(to, e.getKey()));
    }

    static void delete(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) delete(c);
        f.delete();
    }
}
