package io.github.wszqkzqk.pvzportable;

import java.io.File;
import java.io.IOException;

/** Native helpers: xdelta3 patching and archive extraction. */
final class XDelta implements ModImporter.Native {
    private static native String apply(String source, String patch, String out);
    private static native String extractArchive(String archive, String dest);

    XDelta() {
        System.loadLibrary("pvzpatch");
    }

    @Override
    public void patch(File source, File patch, File out) throws IOException {
        String error = apply(source.getPath(), patch.getPath(), out.getPath());
        if (error != null) throw new IOException(error);
    }

    @Override
    public void extract(File archive, File dest) throws IOException {
        String error = extractArchive(archive.getPath(), dest.getPath());
        if (error != null) throw new IOException(error);
    }
}
