package com.ultracam;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;
import android.content.Context;
import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

/** Pulido con Real-ESRGAN sin internet, por bloques, a resolución "4K" (unos 8 MP). */
final class AI {
    interface Progress { void at(int percent); }

    private static final int CORE = 128, PAD = 8, IN = CORE + 2 * PAD, OUT = IN * 4;
    /** Cuánto pesa la IA frente a la foto original; menos de 1 conserva textura. */
    private static final float STRENGTH = 0.7f;

    static volatile boolean cancel;

    /** Devuelve la foto pulida, o null si se canceló. */
    static Bitmap enhance(Context context, Bitmap src, Progress progress) throws Exception {
        double k = Math.min(1, Math.sqrt(8.3e6 / ((double) src.getWidth() * src.getHeight())));
        Bitmap in = k < 1 ? Bitmap.createScaledBitmap(src,
                (int) Math.round(src.getWidth() * k), (int) Math.round(src.getHeight() * k), true) : src;
        int w = in.getWidth(), h = in.getHeight();
        Bitmap result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);

        ByteArrayOutputStream model = new ByteArrayOutputStream();
        try (InputStream is = context.getAssets().open("ia.onnx")) {
            byte[] chunk = new byte[1 << 16];
            for (int n; (n = is.read(chunk)) > 0; ) model.write(chunk, 0, n);
        }

        OrtEnvironment env = OrtEnvironment.getEnvironment();
        FloatBuffer input = ByteBuffer.allocateDirect(3 * IN * IN * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        int[] tile = new int[IN * IN];
        int[] done = new int[CORE * CORE];
        float[] out = new float[3 * OUT * OUT];
        try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(4);
            try (OrtSession session = env.createSession(model.toByteArray(), options)) {
                int total = ((w + CORE - 1) / CORE) * ((h + CORE - 1) / CORE), count = 0;
                for (int top = 0; top < h; top += CORE) {
                    for (int left = 0; left < w; left += CORE) {
                        if (cancel) return null;
                        // bloque con margen; en los bordes se repite el último píxel
                        for (int y = 0; y < IN; y++) {
                            int sy = Math.max(0, Math.min(h - 1, top + y - PAD));
                            for (int x = 0; x < IN; x++) {
                                int sx = Math.max(0, Math.min(w - 1, left + x - PAD));
                                tile[y * IN + x] = in.getPixel(sx, sy);
                            }
                        }
                        for (int c = 0; c < 3; c++)
                            for (int i = 0; i < IN * IN; i++)
                                input.put(c * IN * IN + i, ((tile[i] >> (16 - 8 * c)) & 255) / 255f);
                        input.rewind();
                        try (OnnxTensor tensor = OnnxTensor.createTensor(env, input, new long[]{1, 3, IN, IN});
                             OrtSession.Result r = session.run(Collections.singletonMap("in", tensor))) {
                            ((OnnxTensor) r.get(0)).getFloatBuffer().get(out);
                        }
                        int cw = Math.min(CORE, w - left), ch = Math.min(CORE, h - top);
                        for (int y = 0; y < ch; y++)
                            for (int x = 0; x < cw; x++) {
                                int original = tile[(y + PAD) * IN + x + PAD];
                                int color = 0xff000000;
                                for (int c = 0; c < 3; c++) {
                                    float sum = 0;
                                    int base = c * OUT * OUT + (y + PAD) * 4 * OUT + (x + PAD) * 4;
                                    for (int j = 0; j < 4; j++)
                                        for (int i = 0; i < 4; i++) sum += out[base + j * OUT + i];
                                    int shift = 16 - 8 * c;
                                    float before = (original >> shift) & 255;
                                    float v = before + STRENGTH * (sum / 16f * 255f - before);
                                    color |= Math.max(0, Math.min(255, Math.round(v))) << shift;
                                }
                                done[y * CORE + x] = color;
                            }
                        result.setPixels(done, 0, CORE, left, top, cw, ch);
                        progress.at(++count * 100 / total);
                    }
                }
            }
        } finally {
            if (in != src) in.recycle();
        }
        return result;
    }
}
