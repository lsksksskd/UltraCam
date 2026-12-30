package com.ultracam;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** TIFF RGB de 16 bits sin compresión, ampliado, a partir de la foto del teléfono. */
final class Processor {
    interface Rows {
        /** Fila y de la imagen original en formato ARGB. */
        void get(int y, int[] out);
    }

    static void writeTiff(OutputStream os, Rows src, int w, int h, float scale, int orientation) throws IOException {
        int ow = Math.round(w * scale), oh = Math.round(h * scale);
        long data = (long) ow * oh * 6;
        final int tags = 11;
        int ifd = (int) (8 + data);
        int bits = ifd + 2 + tags * 12 + 4;

        ByteBuffer head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        head.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(ifd);
        os.write(head.array());

        ByteBuffer line = ByteBuffer.allocate(ow * 6).order(ByteOrder.LITTLE_ENDIAN);
        int[] a = new int[w], b = new int[w];
        int loaded = -1;
        for (int y = 0; y < oh; y++) {
            float fy = Math.min(y / scale, h - 1);
            int iy = (int) fy;
            float ty = fy - iy;
            if (iy != loaded) {
                src.get(iy, a);
                src.get(Math.min(iy + 1, h - 1), b);
                loaded = iy;
            }
            line.clear();
            for (int x = 0; x < ow; x++) {
                float fx = Math.min(x / scale, w - 1);
                int ix = (int) fx, nx = Math.min(ix + 1, w - 1);
                float tx = fx - ix;
                for (int shift = 16; shift >= 0; shift -= 8) {
                    float p = (a[ix] >> shift) & 255, q = (a[nx] >> shift) & 255;
                    float r = (b[ix] >> shift) & 255, s = (b[nx] >> shift) & 255;
                    float up = p + (q - p) * tx, down = r + (s - r) * tx;
                    line.putShort((short) (int) ((up + (down - up) * ty) * 257f + .5f));
                }
            }
            os.write(line.array());
        }

        ByteBuffer dir = ByteBuffer.allocate(2 + tags * 12 + 4 + 6).order(ByteOrder.LITTLE_ENDIAN);
        dir.putShort((short) tags);
        entry(dir, 256, 4, 1, ow);
        entry(dir, 257, 4, 1, oh);
        entry(dir, 258, 3, 3, bits);
        entry(dir, 259, 3, 1, 1);
        entry(dir, 262, 3, 1, 2);
        entry(dir, 273, 4, 1, 8);
        entry(dir, 274, 3, 1, orientation);
        entry(dir, 277, 3, 1, 3);
        entry(dir, 278, 4, 1, oh);
        entry(dir, 279, 4, 1, (int) data);
        entry(dir, 284, 3, 1, 1);
        dir.putInt(0).putShort((short) 16).putShort((short) 16).putShort((short) 16);
        os.write(dir.array());
    }

    private static void entry(ByteBuffer b, int tag, int type, int count, int value) {
        b.putShort((short) tag).putShort((short) type).putInt(count).putInt(value);
    }
}
