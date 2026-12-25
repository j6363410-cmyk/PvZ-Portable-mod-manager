package io.github.wszqkzqk.pvzportable;

import java.io.IOException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Converts a 32-bit PC compiled/reanim/*.reanim.compiled back into .reanim XML, which the
 * 64-bit engine can load. The layout follows DefMapReadFromCache() in PvzpLib/Definition.cpp.
 */
final class ReanimConverter {
    private static final int COOKIE = 0xDEADFED4;
    private static final int DEF_SIZE = 16, TRACK_SIZE = 12, TRANSFORM_SIZE = 44;
    private static final int MAX_SIZE = 64 << 20;
    private static final float UNSET = -10000.0f;
    private static final String[] FLOAT_TAGS = {"x", "y", "kx", "ky", "sx", "sy", "f", "a"};

    static byte[] toXml(byte[] compiled) throws IOException {
        try {
            ByteBuffer in = inflate(compiled);
            in.getInt(); // schema hash
            byte[] def = take(in, DEF_SIZE);
            ByteBuffer d = ByteBuffer.wrap(def).order(ByteOrder.LITTLE_ENDIAN);
            int trackCount = d.getInt(4);
            float fps = d.getFloat(8);

            StringBuilder xml = new StringBuilder();
            xml.append("<fps>").append(fps).append("</fps>\n");
            expect(in.getInt(), TRACK_SIZE);
            if (trackCount > 0) {
                ByteBuffer tracks = array(in, trackCount, TRACK_SIZE);
                for (int t = 0; t < trackCount; t++) {
                    xml.append("<track>\n");
                    element(xml, "name", string(in));
                    int frames = tracks.getInt(t * TRACK_SIZE + 8);
                    expect(in.getInt(), TRANSFORM_SIZE);
                    if (frames > 0) {
                        ByteBuffer transforms = array(in, frames, TRANSFORM_SIZE);
                        for (int i = 0; i < frames; i++) {
                            xml.append("<t>");
                            for (int f = 0; f < FLOAT_TAGS.length; f++) {
                                float v = transforms.getFloat(i * TRANSFORM_SIZE + f * 4);
                                if (v != UNSET) element(xml, FLOAT_TAGS[f], String.valueOf(v));
                            }
                            element(xml, "i", string(in));
                            element(xml, "font", string(in));
                            element(xml, "text", string(in));
                            xml.append("</t>\n");
                        }
                    }
                    xml.append("</track>\n");
                }
            }
            if (in.hasRemaining()) throw new IOException("Unexpected data after animation");
            return xml.toString().getBytes(StandardCharsets.ISO_8859_1);
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException | DataFormatException e) {
            throw new IOException("Unreadable compiled animation", e);
        }
    }

    private static ByteBuffer inflate(byte[] data) throws IOException, DataFormatException {
        ByteBuffer head = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (head.getInt() != COOKIE) throw new IOException("Not a compiled definition");
        int size = head.getInt();
        if (size <= 0 || size > MAX_SIZE) throw new IOException("Bad definition size");
        byte[] out = new byte[size];
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(data, 8, data.length - 8);
            int done = 0;
            while (done < size) {
                int n = inflater.inflate(out, done, size - done);
                if (n == 0) throw new IOException("Compiled definition is truncated");
                done += n;
            }
        } finally {
            inflater.end();
        }
        return ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static byte[] take(ByteBuffer in, int length) throws IOException {
        if (length < 0 || length > in.remaining()) throw new IOException("Compiled definition is truncated");
        byte[] out = new byte[length];
        in.get(out);
        return out;
    }

    private static ByteBuffer array(ByteBuffer in, int count, int size) throws IOException {
        if (count > in.remaining() / size) throw new IOException("Bad array length");
        return ByteBuffer.wrap(take(in, count * size)).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static String string(ByteBuffer in) throws IOException {
        return new String(take(in, in.getInt()), StandardCharsets.ISO_8859_1);
    }

    private static void expect(int actual, int wanted) throws IOException {
        if (actual != wanted) throw new IOException("Not a 32-bit PC animation");
    }

    private static void element(StringBuilder xml, String tag, String value) {
        if (value.isEmpty()) return;
        xml.append('<').append(tag).append('>')
           .append(value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"))
           .append("</").append(tag).append('>');
    }
}
