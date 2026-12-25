package io.github.wszqkzqk.pvzportable;

import java.io.*;
import java.util.*;

/**
 * Turns a mod ZIP into a profile directory:
 *   game/     main.pak + properties/ for the native engine
 *   windows/  complete folder for a Windows emulator (only for exe/dll mods)
 */
final class ModImporter {
    interface Native {
        void patch(File source, File patch, File out) throws IOException;
        void extract(File archive, File dest) throws IOException;
    }

    static final class Result {
        boolean needsWindows;
        boolean hasData;
        final List<String> notes = new ArrayList<>();
    }

    private static final List<String> ASSET_DIRS = Arrays.asList(
        "properties", "images", "reanim", "particles", "sounds", "data", "compiled");

    private final File baseGame;     // vanilla main.pak + properties/
    private final File baseWindows;  // user's original .exe / .dll files (may not exist)
    private final Native tools;

    ModImporter(File baseGame, File baseWindows, Native tools) {
        this.baseGame = baseGame;
        this.baseWindows = baseWindows;
        this.tools = tools;
    }

    /** source is an archive, or a single .pak / patch / .exe / .dll named fileName. */
    Result build(File source, String fileName, File profile) throws IOException {
        File staging = new File(profile, "staging");
        File work = new File(profile, "windows");
        if (!staging.isDirectory() && !staging.mkdirs()) throw new IOException("Cannot create " + staging);
        String lower = fileName.toLowerCase(Locale.ROOT);
        if (lower.matches(".*\\.(pak|xdelta|vcdiff|xd3|exe|dll)")) {
            copy(source, new File(staging, lower.endsWith(".pak") ? "main.pak" : new File(fileName).getName()));
        } else {
            tools.extract(source, staging);
        }
        File root = findRoot(staging);

        Map<String, File> modFiles = new TreeMap<>();
        walk(root, "", modFiles);
        List<String> patches = new ArrayList<>();
        boolean hasPak = false, nestedPak = false;
        for (String p : modFiles.keySet()) {
            String l = p.toLowerCase(Locale.ROOT);
            if (l.endsWith(".xdelta") || l.endsWith(".vcdiff") || l.endsWith(".xd3")) patches.add(p);
            if (l.equals("main.pak")) hasPak = true;
            else if (l.endsWith("/main.pak")) nestedPak = true;
        }
        if (nestedPak && !hasPak) {
            throw new IOException("This archive holds several versions of the mod. "
                + "Extract it and re-zip only the folder you want.");
        }

        File basePak = new File(baseGame, "main.pak");
        Map<String, File> originals = new LinkedHashMap<>();
        File[] win = baseWindows.listFiles();
        if (win != null) {
            Arrays.sort(win);
            for (File f : win) originals.put(f.getName(), f);
        }
        originals.put("main.pak", basePak);

        Result result = new Result();
        applyPatches(patches, modFiles, originals.values(), work, result);
        for (String p : modFiles.keySet()) {
            String l = p.toLowerCase(Locale.ROOT);
            if (l.endsWith(".exe") || l.endsWith(".dll") || l.endsWith(".asi")) result.needsWindows = true;
        }

        // Only build the Windows folder (a second copy of the game data) when it is needed.
        if (result.needsWindows) {
            for (Map.Entry<String, File> e : originals.entrySet()) {
                File dest = new File(work, e.getKey());
                if (!dest.exists()) copy(e.getValue(), dest);
            }
            copyTree(new File(baseGame, "properties"), new File(work, "properties"));
            for (Map.Entry<String, File> e : modFiles.entrySet()) {
                if (!patches.contains(e.getKey())) copy(e.getValue(), resolveIgnoringCase(work, e.getKey()));
            }
        }

        buildNative(basePak, work, modFiles, new File(profile, "game"), result);

        delete(staging);
        if (!result.needsWindows) delete(work);
        return result;
    }

    /** Tries every patch against every original file; xdelta checksums reject wrong pairs. */
    private void applyPatches(List<String> patches, Map<String, File> modFiles, Collection<File> targets,
                              File work, Result result) throws IOException {
        if (patches.isEmpty()) return;
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Cannot create " + work);
        Set<File> done = new HashSet<>();
        String lastError = "";
        for (String name : patches) {
            for (File target : targets) {
                if (done.contains(target)) continue;
                File out = new File(work, target.getName() + ".patched");
                try {
                    tools.patch(target, modFiles.get(name), out);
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
        if (!game.isDirectory() && !game.mkdirs()) throw new IOException("Cannot create " + game);
        copyTree(new File(baseGame, "properties"), new File(game, "properties"));

        // A patched or replaced main.pak wins over the original.
        File source = basePak;
        File patched = new File(work, "main.pak");
        if (patched.isFile()) source = patched;
        for (Map.Entry<String, File> e : modFiles.entrySet()) {
            if (e.getKey().equalsIgnoreCase("main.pak")) source = e.getValue();
        }

        File converted = new File(game, "converted");
        try (PakFile pak = new PakFile(source); PakFile base = new PakFile(basePak)) {
            for (Map.Entry<String, File> e : modFiles.entrySet()) {
                String[] parts = e.getKey().split("/");
                String top = parts[0].toLowerCase(Locale.ROOT);
                if (parts.length < 2 || !ASSET_DIRS.contains(top)) continue;
                if (top.equals("properties")) {
                    copy(e.getValue(), resolveIgnoringCase(game, e.getKey()));
                    result.hasData = true;
                    if (!pak.entries.containsKey(PakFile.key(e.getKey()))) continue;
                }
                // The engine prefers pak entries over loose files, so overlays go into the pak.
                pak.put(e.getKey(), e.getValue());
            }

            List<String> compiled = new ArrayList<>();
            for (Map.Entry<String, PakFile.Entry> e : pak.entries.entrySet()) {
                PakFile.Entry old = base.entries.get(e.getKey());
                if (old != null && old.size == e.getValue().size && base.crc(old) == pak.crc(e.getValue())) continue;
                result.hasData = true;
                String k = e.getKey();
                if (k.startsWith("compiled/") && k.endsWith(".compiled")) compiled.add(k);
            }

            // Mods often ship only compiled definitions, which the 64-bit engine cannot read.
            int done = 0, failed = 0;
            for (String k : compiled) {
                String name = k.substring("compiled/".length(), k.length() - ".compiled".length());
                PakFile.Entry now = pak.entries.get(name), was = base.entries.get(name);
                if (now != null && (was == null || was.size != now.size || base.crc(was) != pak.crc(now))) {
                    continue; // the mod ships its own source
                }
                if (!name.endsWith(".reanim")) {
                    failed++;
                    continue;
                }
                try {
                    File out = new File(converted, done + ".reanim");
                    write(out, ReanimConverter.toXml(pak.read(pak.entries.get(k))));
                    pak.put(name, out);
                    done++;
                } catch (IOException e) {
                    failed++;
                }
            }
            if (done > 0) result.notes.add("Converted " + done + " compiled animation(s).");
            if (failed > 0) {
                result.notes.add(failed + " particle or other compiled change(s) will not show in the native engine.");
            }
            pak.write(new File(game, "main.pak"));
        }
        delete(converted);
    }

    private static void write(File file, byte[] data) throws IOException {
        File parent = file.getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) throw new IOException("Cannot create " + parent);
        try (OutputStream os = new FileOutputStream(file)) {
            os.write(data);
        }
    }

    /** Finds the shallowest folder that looks like a mod, skipping wrappers and readmes. */
    private static File findRoot(File top) {
        List<File> level = Collections.singletonList(top);
        while (!level.isEmpty()) {
            List<File> hits = new ArrayList<>();
            List<File> next = new ArrayList<>();
            for (File dir : level) {
                File[] children = dir.listFiles();
                if (children == null) continue;
                boolean hit = false;
                for (File c : children) {
                    String n = c.getName().toLowerCase(Locale.ROOT);
                    if (c.isDirectory()) {
                        hit |= ASSET_DIRS.contains(n);
                        next.add(c);
                    } else {
                        hit |= n.matches(".*\\.(pak|exe|dll|xdelta|vcdiff|xd3)");
                    }
                }
                if (hit) hits.add(dir);
            }
            if (!hits.isEmpty()) return hits.size() == 1 ? hits.get(0) : top;
            level = next;
        }
        return top;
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
