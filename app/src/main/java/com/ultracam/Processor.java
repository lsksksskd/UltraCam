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

    private final java.util.List<byte[][]> shots = new java.util.ArrayList<>();
    /** Matriz de color 4x5 (como ColorMatrix) del filtro elegido; null = natural. */
    float[] filter;

    /** y: w*h bytes; u, v: (w/2)*(h/2) bytes. Los arreglos quedan guardados. */
    void add(byte[] y, byte[] u, byte[] v) {
        shots.add(new byte[][]{y, u, v});
    }

    private long sharpness(byte[] y) {
        long sum = 0;
        for (int r = h / 8; r < h * 7 / 8; r += 7)
            for (int c = w / 8; c < w * 7 / 8; c += 7) {
                int i = r * w + c, v = y[i] & 255;
                int a = v - (y[i + 2] & 255), b = v - (y[i + 2 * w] & 255);
                sum += a * a + b * b;
            }
        return sum;
    }

    /** Alinea por bloques y promedia todas las tomas sobre la más nítida. */
    void merge() {
        byte[][] base = shots.get(0);
        long best = -1;
        for (byte[][] f : shots) {
            long sc = sharpness(f[0]);
            if (sc > best) { best = sc; base = f; }
        }
        ref = base[0];
        final int tile = 256;
        for (byte[][] f : shots) {
            int[] g = f == base ? new int[]{0, 0} : align(f[0]);
            for (int top = 0; top < h; top += tile)
                for (int left = 0; left < w; left += tile) {
                    int bottom = Math.min(top + tile, h), right = Math.min(left + tile, w);
                    int[] d = f == base ? g : refine(f[0], g, left, top, right, bottom);
                    accumulate(f, d[0], d[1], left, top, right, bottom);
                }
            frames++;
        }
        shots.clear();
    }

    private int[] refine(byte[] y, int[] g, int left, int top, int right, int bottom) {
        long best = Long.MAX_VALUE;
        int bx = g[0], by = g[1];
        for (int j = -3; j <= 3; j++)
            for (int i = -3; i <= 3; i++) {
                int dx = g[0] + i, dy = g[1] + j;
                long sad = Math.abs(i) + Math.abs(j);
                for (int r = top; r < bottom; r += 5)
                    for (int c = left; c < right; c += 5)
                        sad += Math.abs((y[clamp(r + dy, h - 1) * w + clamp(c + dx, w - 1)] & 255)
                                - (ref[r * w + c] & 255));
                if (sad < best) { best = sad; bx = dx; by = dy; }
            }
        return new int[]{bx, by};
    }

    private void accumulate(byte[][] f, int dx, int dy, int left, int top, int right, int bottom) {
        byte[] y = f[0], u = f[1], v = f[2];
        for (int r = top; r < bottom; r++) {
            int sr = clamp(r + dy, h - 1);
            for (int c = left; c < right; c++) {
                int i = r * w + c;
                int val = y[sr * w + clamp(c + dx, w - 1)] & 255;
                int b = ref[i] & 255;
                // anti-fantasmas: si algo se movió, se usa la toma base
                sumY[i] += Math.abs(val - b) > 18 ? b : val;
            }
        }
        int cw = w / 2, ch = h / 2;
        for (int r = top / 2; r < bottom / 2; r++) {
            int sr = clamp(r + dy / 2, ch - 1);
            for (int c = left / 2; c < right / 2; c++) {
                int src = sr * cw + clamp(c + dx / 2, cw - 1);
                sumU[r * cw + c] += u[src] & 255;
                sumV[r * cw + c] += v[src] & 255;
            }
        }
    }

    /** Desplazamiento global respecto a la toma base, para corregir el pulso. */
    int[] align(byte[] y) {
        int bx = 0, by = 0;
        for (int step = 16; step >= 1; step /= 2) {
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
        float r = limit(y + 1.402f * v);
        float g = limit(y - 0.344136f * u - 0.714136f * v);
        float bl = limit(y + 1.772f * u);
        float[] m = filter;
        if (m == null) {
            out[0] = r; out[1] = g; out[2] = bl;
        } else {
            for (int k = 0; k < 3; k++)
                out[k] = limit(m[k * 5] * r + m[k * 5 + 1] * g + m[k * 5 + 2] * bl + m[k * 5 + 4]);
        }
    }

    /** Realza el detalle fino sin amplificar el ruido ni crear halos grandes. */
    private static float sharpen(float l, float a, float b, float c, float d, float amount) {
        float detail = l - (a + b + c + d) / 4f;
        float gain = Math.abs(detail) < 1.5f ? amount * 0.3f : amount;
        float out = l + gain * detail;
        float lo = Math.min(l, Math.min(Math.min(a, b), Math.min(c, d))) - 14;
        float hi = Math.max(l, Math.max(Math.max(a, b), Math.max(c, d))) + 14;
        return limit(Math.max(lo, Math.min(hi, out)));
    }

    private static float limit(float f) {
        return f < 0 ? 0 : (f > 255 ? 255 : f);
    }

    /** Fila ARGB a resolución del sensor, para la copia JPEG. */
    void argbRow(int y, int[] out) {
        float[] p = new float[3];
        for (int x = 0; x < w; x++) {
            float l = luma(x, y);
            float fine = sharpen(l, luma(x - 1, y), luma(x + 1, y), luma(x, y - 1), luma(x, y + 1), 1.5f);
            float wide = l - (luma(x - 5, y) + luma(x + 5, y) + luma(x, y - 5) + luma(x, y + 5)) / 4f;
            rgb(limit(fine + 0.25f * Math.max(-30, Math.min(30, wide))), x / 2f, y / 2f, p);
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
                float l = sharpen(cur[x], cur[Math.max(x - 1, 0)], cur[Math.min(x + 1, ow - 1)], prev[x], next[x], 1.8f);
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
