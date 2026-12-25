package io.github.wszqkzqk.pvzportable;

import java.io.File;
import java.io.IOException;

/** Native xdelta3 decoder. */
final class XDelta implements ModImporter.Patcher {
    private static native String apply(String source, String patch, String out);

    XDelta() {
        System.loadLibrary("pvzpatch");
    }

    @Override
    public void patch(File source, File patch, File out) throws IOException {
        String error = apply(source.getPath(), patch.getPath(), out.getPath());
        if (error != null) throw new IOException(error);
    }
}
