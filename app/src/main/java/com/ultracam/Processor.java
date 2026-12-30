package com.ultracam;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Apilado multi-cuadro (menos ruido), reescalado, nitidez y TIFF de 16 bits. */
final class Processor {
    final int w, h;
    private final char[] sumY, sumU, sumV;
    private byte[] ref;
    private int frames;

    Processor(int w, int h) {
        this.w = w;
        this.h = h;
        sumY = new char[w * h];
        sumU = new char[(w / 2) * (h / 2)];
        sumV = new char[(w / 2) * (h / 2)];
    }

    /** y: w*h bytes; u, v: (w/2)*(h/2) bytes. Máximo 16 cuadros. */
    void add(byte[] y, byte[] u, byte[] v) {
        if (ref == null) ref = y.clone();
        int[] d = align(y);
        int dx = d[0], dy = d[1];
        for (int r = 0; r < h; r++) {
            int sr = clamp(r + dy, h - 1);
            for (int c = 0; c < w; c++) {
                int i = r * w + c;
                int val = y[sr * w + clamp(c + dx, w - 1)] & 255;
                int base = ref[i] & 255;
                // anti-fantasmas: si algo se movió, se usa el primer cuadro
                sumY[i] += Math.abs(val - base) > 24 ? base : val;
            }
        }
        int cw = w / 2, ch = h / 2;
        for (int r = 0; r < ch; r++) {
            int sr = clamp(r + dy / 2, ch - 1);
            for (int c = 0; c < cw; c++) {
                int s = sr * cw + clamp(c + dx / 2, cw - 1);
                sumU[r * cw + c] += u[s] & 255;
                sumV[r * cw + c] += v[s] & 255;
            }
        }
        frames++;
    }

    /** Desplazamiento global (par) respecto al primer cuadro, para corregir el pulso. */
    int[] align(byte[] y) {
        int bx = 0, by = 0;
        for (int step = 16; step >= 2; step /= 2) {
            long best = Long.MAX_VALUE;
            int cx = bx, cy = by;
            int range = step == 16 ? 4 : 1;
            for (int j = -range; j <= range; j++) {
                for (int i = -range; i <= range; i++) {
                    int dx = cx + i * step, dy = cy + j * step;
                    long sad = 0;
                    for (int r = 96; r < h - 96; r += 13)
                        for (int c = 96; c < w - 96; c += 13)
                            sad += Math.abs((y[clamp(r + dy, h - 1) * w + clamp(c + dx, w - 1)] & 255)
                                    - (ref[r * w + c] & 255));
                    // en empate, preferir no mover
                    if (sad < best || (sad == best && Math.abs(dx) + Math.abs(dy) < Math.abs(bx) + Math.abs(by))) {
                        best = sad;
                        bx = dx;
                        by = dy;
                    }
                }
            }
        }
        return new int[]{bx, by};
    }

    private static int clamp(int v, int max) {
        return v < 0 ? 0 : (v > max ? max : v);
    }

    private static float cubic(float a, float b, float c, float d, float t) {
        return b + 0.5f * t * (c - a + t * (2 * a - 5 * b + 4 * c - d + t * (3 * (b - c) + d - a)));
    }

    private float luma(int x, int y) {
        return sumY[clamp(y, h - 1) * w + clamp(x, w - 1)] / (float) frames;
    }

    private void scaledLuma(int oy, float scale, float[] out) {
        float fy = oy / scale;
        int iy = (int) fy;
        float ty = fy - iy;
        float[] col = new float[4];
        for (int ox = 0; ox < out.length; ox++) {
            float fx = ox / scale;
            int ix = (int) fx;
            float tx = fx - ix;
            for (int k = 0; k < 4; k++) {
                int yy = iy + k - 1;
                col[k] = cubic(luma(ix - 1, yy), luma(ix, yy), luma(ix + 1, yy), luma(ix + 2, yy), tx);
            }
            out[ox] = cubic(col[0], col[1], col[2], col[3], ty);
        }
    }

    private float chroma(char[] p, float x, float y) {
        int cw = w / 2, ch = h / 2;
        int ix = (int) x, iy = (int) y;
        float tx = x - ix, ty = y - iy;
        int x0 = clamp(ix, cw - 1), x1 = clamp(ix + 1, cw - 1);
        int y0 = clamp(iy, ch - 1) * cw, y1 = clamp(iy + 1, ch - 1) * cw;
        float a = p[y0 + x0] + (p[y0 + x1] - p[y0 + x0]) * tx;
        float b = p[y1 + x0] + (p[y1 + x1] - p[y1 + x0]) * tx;
        return (a + (b - a) * ty) / frames - 128f;
    }

    /** RGB en rango 0..255 con un leve aumento de saturación. */
    private void rgb(float y, float x, float row, float[] out) {
        float u = chroma(sumU, x, row) * 1.08f, v = chroma(sumV, x, row) * 1.08f;
        out[0] = limit(y + 1.402f * v);
        out[1] = limit(y - 0.344136f * u - 0.714136f * v);
        out[2] = limit(y + 1.772f * u);
    }

    private static float limit(float f) {
        return f < 0 ? 0 : (f > 255 ? 255 : f);
    }

    /** Fila ARGB a resolución del sensor, para la copia JPEG. */
    void argbRow(int y, int[] out) {
        float[] p = new float[3];
        for (int x = 0; x < w; x++) {
            float l = luma(x, y);
            float blur = (luma(x - 1, y) + luma(x + 1, y) + luma(x, y - 1) + luma(x, y + 1)) / 4f;
            rgb(limit(l + 0.6f * (l - blur)), x / 2f, y / 2f, p);
            out[x] = 0xff000000 | ((int) (p[0] + .5f) << 16) | ((int) (p[1] + .5f) << 8) | (int) (p[2] + .5f);
        }
    }

    /** TIFF RGB de 16 bits sin compresión, escrito fila por fila. */
    void writeTiff(OutputStream os, float scale, int orientation) throws IOException {
        int ow = Math.round(w * scale), oh = Math.round(h * scale);
        long data = (long) ow * oh * 6;
        final int tags = 11;
        int ifd = (int) (8 + data);
        int bits = ifd + 2 + tags * 12 + 4;

        ByteBuffer head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        head.put((byte) 'I').put((byte) 'I').putShort((short) 42).putInt(ifd);
        os.write(head.array());

        ByteBuffer line = ByteBuffer.allocate(ow * 6).order(ByteOrder.LITTLE_ENDIAN);
        float[] prev = new float[ow], cur = new float[ow], next = new float[ow];
        float[] p = new float[3];
        scaledLuma(0, scale, cur);
        System.arraycopy(cur, 0, prev, 0, ow);
        for (int y = 0; y < oh; y++) {
            scaledLuma(Math.min(y + 1, oh - 1), scale, next);
            line.clear();
            for (int x = 0; x < ow; x++) {
                float blur = (cur[Math.max(x - 1, 0)] + cur[Math.min(x + 1, ow - 1)] + prev[x] + next[x]) / 4f;
                float l = limit(cur[x] + 0.8f * (cur[x] - blur));
                rgb(l, x / scale / 2f, y / scale / 2f, p);
                for (int k = 0; k < 3; k++) line.putShort((short) (int) (p[k] * 257f + .5f));
            }
            os.write(line.array());
            float[] t = prev;
            prev = cur;
            cur = next;
            next = t;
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
