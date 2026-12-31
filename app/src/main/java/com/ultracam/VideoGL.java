package com.ultracam;

import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Pasa cada cuadro de la cámara por la GPU (filtro + mejora) antes de grabarlo. */
final class VideoGL {
    private final int w, h;
    private static final String VERTEX =
            "attribute vec2 pos;\n"
            + "uniform mat4 m;\n"
            + "uniform float flip;\n"
            + "varying vec2 uv;\n"
            + "void main() {\n"
            + "  vec2 q = pos * 0.5 + 0.5;\n"
            // el video se guarda en horizontal, como el sensor
            + "  vec2 t = flip > 0.5 ? vec2(1.0 - q.y, q.x) : vec2(q.y, 1.0 - q.x);\n"
            + "  uv = (m * vec4(t, 0.0, 1.0)).xy;\n"
            + "  gl_Position = vec4(pos, 0.0, 1.0);\n"
            + "}\n";
    private static final String FRAGMENT =
            "#extension GL_OES_EGL_image_external : require\n"
            + "precision highp float;\n"
            + "uniform samplerExternalOES tex;\n"
            + "uniform vec2 ex;\n"
            + "uniform vec2 ey;\n"
            + "uniform float s;\n"
            + "uniform float px;\n"
            + "uniform mat3 color;\n"
            + "uniform vec3 shift;\n"
            + "varying vec2 uv;\n"
            + "vec3 at(vec2 p) { return clamp(color * texture2D(tex, p).rgb + shift, 0.0, 1.0); }\n"
            + "float lum(vec3 c) { return dot(c, vec3(0.301, 0.586, 0.113)); }\n"
            + "float around(float d) {\n"
            + "  return (lum(at(uv + ex * d)) + lum(at(uv - ex * d))\n"
            + "        + lum(at(uv + ey * d)) + lum(at(uv - ey * d))) * 0.25;\n"
            + "}\n"
            + "void main() {\n"
            + "  vec3 c = at(uv);\n"
            + "  if (s > 0.0) {\n"
            + "    float l = lum(c);\n"
            + "    float detail = clamp(l - around(px), -0.04, 0.04);\n"
            + "    float clarity = clamp(l - around(px * 9.0), -0.08, 0.08);\n"
            + "    float n = clamp(l + s * (0.55 * detail + 0.2 * clarity), 0.0, 1.0);\n"
            + "    n += s * (0.35 * n * (1.0 - n) * (1.0 - n) - 0.12 * n * n * (1.0 - n));\n"
            + "    c += n - l;\n"
            + "    c = vec3(n) + (c - vec3(n)) * (1.0 + 0.08 * s) + vec3(0.012, 0.0, -0.012) * s * n * (1.0 - n) * 4.0;\n"
            + "  }\n"
            + "  gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);\n"
            + "}\n";

    volatile float strength;
    volatile float[] filter;
    volatile boolean recording;
    Surface input;

    private final HandlerThread thread = new HandlerThread("video-gl");
    private final Handler handler;
    private final boolean flip;
    private EGLDisplay display;
    private EGLContext context;
    private EGLSurface surface;
    private SurfaceTexture texture;
    private int program;
    private final float[] matrix = new float[16];
    private FloatBuffer quad;
    private Exception error;

    VideoGL(Surface output, int sensorOrientation, int width, int height) throws Exception {
        w = width;
        h = height;
        flip = sensorOrientation == 270;
        thread.start();
        handler = new Handler(thread.getLooper());
        CountDownLatch ready = new CountDownLatch(1);
        handler.post(() -> {
            try {
                setup(output);
            } catch (Exception e) {
                error = e;
            }
            ready.countDown();
        });
        if (!ready.await(3, TimeUnit.SECONDS) || error != null) {
            release();
            throw error != null ? error : new RuntimeException("La GPU no respondió");
        }
    }

    private void setup(Surface output) {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        EGL14.eglInitialize(display, version, 0, version, 1);
        int[] wanted = {EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, 0x3142 /* EGL_RECORDABLE_ANDROID */, 1,
                EGL14.EGL_NONE};
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0);
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
        surface = EGL14.eglCreateWindowSurface(display, configs[0], output, new int[]{EGL14.EGL_NONE}, 0);
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) throw new RuntimeException("EGL falló");

        program = GLES20.glCreateProgram();
        GLES20.glAttachShader(program, compile(GLES20.GL_VERTEX_SHADER, VERTEX));
        GLES20.glAttachShader(program, compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT));
        GLES20.glLinkProgram(program);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException(GLES20.glGetProgramInfoLog(program));

        quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer();
        quad.put(new float[]{-1, -1, 1, -1, -1, 1, 1, 1}).position(0);

        int[] id = new int[1];
        GLES20.glGenTextures(1, id, 0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, id[0]);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        texture = new SurfaceTexture(id[0]);
        texture.setDefaultBufferSize(w, h);
        texture.setOnFrameAvailableListener(t -> draw(), handler);
        input = new Surface(texture);
    }

    private static int compile(int type, String code) {
        int shader = GLES20.glCreateShader(type);
        GLES20.glShaderSource(shader, code);
        GLES20.glCompileShader(shader);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) throw new RuntimeException(GLES20.glGetShaderInfoLog(shader));
        return shader;
    }

    private void draw() {
        if (texture == null) return;
        texture.updateTexImage();
        if (!recording) return;
        texture.getTransformMatrix(matrix);
        GLES20.glViewport(0, 0, w, h);
        GLES20.glUseProgram(program);
        int pos = GLES20.glGetAttribLocation(program, "pos");
        GLES20.glEnableVertexAttribArray(pos);
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glUniformMatrix4fv(uniform("m"), 1, false, matrix, 0);
        GLES20.glUniform1f(uniform("flip"), flip ? 1 : 0);
        // un píxel del video, en coordenadas de la textura (ejes girados 90 grados)
        GLES20.glUniform2f(uniform("ex"), matrix[4] / w, matrix[5] / w);
        GLES20.glUniform2f(uniform("ey"), matrix[0] / h, matrix[1] / h);
        GLES20.glUniform1f(uniform("s"), strength);
        GLES20.glUniform1f(uniform("px"), h / 1080f);
        float[] f = filter;
        float[] color = {1, 0, 0, 0, 1, 0, 0, 0, 1};
        float[] shift = {0, 0, 0};
        if (f != null) {
            for (int row = 0; row < 3; row++) {
                for (int col = 0; col < 3; col++) color[col * 3 + row] = f[row * 5 + col];
                shift[row] = f[row * 5 + 4] / 255f;
            }
        }
        GLES20.glUniformMatrix3fv(uniform("color"), 1, false, color, 0);
        GLES20.glUniform3f(uniform("shift"), shift[0], shift[1], shift[2]);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        // mismo reloj que el audio
        EGLExt.eglPresentationTimeANDROID(display, surface, System.nanoTime());
        EGL14.eglSwapBuffers(display, surface);
    }

    private int uniform(String name) {
        return GLES20.glGetUniformLocation(program, name);
    }

    /** Termina de dibujar y libera la GPU; llamar antes de detener el grabador. */
    void release() {
        CountDownLatch done = new CountDownLatch(1);
        handler.post(() -> {
            recording = false;
            if (input != null) input.release();
            if (texture != null) texture.release();
            texture = null;
            if (display != null) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surface != null) EGL14.eglDestroySurface(display, surface);
                if (context != null) EGL14.eglDestroyContext(display, context);
            }
            done.countDown();
        });
        try {
            done.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) { }
        thread.quitSafely();
    }
}
