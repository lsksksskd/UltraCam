package com.ultracam;

/** La misma mejora que se ve en vivo (nitidez, claridad, contraste y color), aplicada a la foto. */
final class Enhancer {
    interface Image {
        void get(int y, int[] row);
        void set(int y, int[] row);
    }

    static void apply(Image img, int w, int h, float s) {
        byte[] luma = new byte[w * h];
        int[] row = new int[w];
        for (int y = 0; y < h; y++) {
            img.get(y, row);
            for (int x = 0; x < w; x++) {
                int p = row[x];
                luma[y * w + x] = (byte) ((77 * ((p >> 16) & 255) + 150 * ((p >> 8) & 255) + 29 * (p & 255)) >> 8);
            }
        }
        int r = Math.max(1, Math.round(Math.min(w, h) / 1080f)), big = r * 9;
        for (int y = 0; y < h; y++) {
            img.get(y, row);
            for (int x = 0; x < w; x++) {
                float l = (luma[y * w + x] & 255) / 255f;
                float detail = l - around(luma, w, h, x, y, r);
                float clarity = l - around(luma, w, h, x, y, big);
                float n = clamp(l + s * (1.6f * limit(detail, .12f) + .5f * limit(clarity, .2f)), 0, 1);
                n += (n * n * (3 - 2 * n) - n) * .25f * s;
                int p = row[x], out = 0xff000000;
                for (int shift = 16; shift >= 0; shift -= 8) {
                    float c = ((p >> shift) & 255) / 255f + (n - l);
                    c = n + (c - n) * (1 + .18f * s);
                    out |= (int) (clamp(c, 0, 1) * 255 + .5f) << shift;
                }
                row[x] = out;
            }
            img.set(y, row);
        }
    }

    private static float around(byte[] l, int w, int h, int x, int y, int d) {
        return ((l[y * w + Math.max(x - d, 0)] & 255) + (l[y * w + Math.min(x + d, w - 1)] & 255)
                + (l[Math.max(y - d, 0) * w + x] & 255) + (l[Math.min(y + d, h - 1) * w + x] & 255)) / 1020f;
    }

    private static float limit(float v, float m) {
        return clamp(v, -m, m);
    }

    private static float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
