package com.ultracam;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.content.Intent;
import android.hardware.camera2.params.MeteringRectangle;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.media.MediaMetadataRetriever;
import android.media.MediaActionSound;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Range;
import android.util.Size;
import android.view.*;
import android.widget.*;

import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Locale;
import java.util.Arrays;
import java.util.List;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final int FRAMES = 3;

    private TextureView view;
    private TextView status;
    private Button mode;
    private HandlerThread thread;
    private Handler bg;
    private CameraManager manager;
    private String cameraId;
    private int sensorOrientation;
    private Size photoSize;
    private CameraDevice camera;
    private CameraCaptureSession session;
    private Surface previewSurface;
    private ImageReader reader;
    private MediaRecorder recorder;
    private Uri videoUri;
    private ParcelFileDescriptor videoFile;
    private boolean videoMode, recording, busy;
    private boolean capturing;
    private byte[] best;
    private int received;

    private static final String[] NAMES = {"✨ Natural", "🌈 Vivo", "🔥 Cálido", "❄️ Frío", "🖤 B y N", "📼 Retro"};
    private static final float[][] FILTERS = {
        null,
        {1.35f,-0.25f,-0.1f,0,0,  -0.12f,1.22f,-0.1f,0,0,  -0.12f,-0.25f,1.37f,0,0,  0,0,0,1,0},
        {1.12f,0,0,0,10,  0,1.02f,0,0,3,  0,0,0.86f,0,0,  0,0,0,1,0},
        {0.9f,0,0,0,0,  0,1.0f,0,0,2,  0,0,1.14f,0,8,  0,0,0,1,0},
        {0.33f,0.56f,0.11f,0,0,  0.33f,0.56f,0.11f,0,0,  0.33f,0.56f,0.11f,0,0,  0,0,0,1,0},
        {0.9f,0.15f,0,0,18,  0.05f,0.88f,0.05f,0,10,  0,0.1f,0.72f,0,14,  0,0,0,1,0}};
    private int filter, delay;
    private boolean enhance = true;
    private float strength = 0.5f;
    private FrameLayout holder;
    private VideoGL gl;
    private boolean fps60, hasFlash;
    private int flashMode, expected = FRAMES; // 0 apagado, 1 flash, 2 Cyber-shot
    private TextView flashButton, macroButton;
    private boolean macro;
    private int flashEv; // compensación para que el flash no queme la foto
    private String lens = "";
    private Range<Integer> range60 = new Range<>(60, 60);
    private String info60 = "";
    private TextView quality;
    private int noiseMode = CaptureRequest.NOISE_REDUCTION_MODE_FAST;
    private Shutter shutter;
    private FocusRing ring;
    private View flash;
    private TextView thumb, timer, countdown;
    private final List<TextView> chips = new ArrayList<>();
    private Uri lastPhoto;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final MediaActionSound sound = new MediaActionSound();
    private Rect active;
    private Runnable afterFocus;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        // la mejora en vivo se aplica al contenedor de la vista previa
        holder = new FrameLayout(this);
        holder.addView(view, new FrameLayout.LayoutParams(-1, -1));
        holder.addOnLayoutChangeListener((v, a1, b1, c1, d1, e1, f1, g1, h1) -> v.post(this::updateLive));
        root.addView(holder, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        ring = new FocusRing();
        root.addView(ring, new FrameLayout.LayoutParams(-1, -1));
        flash = new View(this);
        flash.setBackgroundColor(Color.WHITE);
        flash.setAlpha(0);
        root.addView(flash, new FrameLayout.LayoutParams(-1, -1));

        status = pill("", 0x99000000);
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        top.topMargin = dp(36);
        root.addView(status, top);
        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.VERTICAL);
        tools.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView live = pill("✨ Mejora: Sí", 0xff8a2bff);
        SeekBar bar0 = new SeekBar(this);
        bar0.setMax(100);
        bar0.setProgress(50);
        bar0.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int value, boolean user) {
                strength = value / 100f;
                updateLive();
            }
            @Override
            public void onStartTrackingTouch(SeekBar sb) { }
            @Override
            public void onStopTrackingTouch(SeekBar sb) { }
        });
        live.setOnClickListener(v -> {
            enhance = !enhance;
            live.setText(enhance ? "✨ Mejora: Sí" : "✨ Mejora: No");
            live.setBackground(round(enhance ? 0xff8a2bff : 0x99000000, dp(30)));
            bar0.setVisibility(enhance ? View.VISIBLE : View.INVISIBLE);
            updateLive();
        });
        quality = pill("🎞 4K · 30", 0x99000000);
        quality.setVisibility(View.GONE);
        quality.setOnClickListener(v -> {
            if (recording) return;
            fps60 = !fps60;
            quality.setText(fps60 ? "🎞 1080p · 60" : "🎞 4K · 30");
            closeCamera();
            openCamera();
        });
        flashButton = pill("⚡ Flash: No", 0x99000000);
        flashButton.setOnClickListener(v -> {
            if (busy || recording) return;
            if (!hasFlash) {
                say("Esta cámara no tiene flash");
                return;
            }
            flashMode = (flashMode + 1) % 3;
            flashButton.setText(flashMode == 0 ? "⚡ Flash: No" : flashMode == 1 ? "⚡ Flash: Sí" : "📸 Cyber-shot");
            flashButton.setBackground(round(flashMode == 0 ? 0x99000000 : 0xff0a66ff, dp(30)));
            if (videoMode) {
                closeCamera();
                openCamera();
            }
        });
        tools.addView(flashButton);
        macroButton = pill("🌸 Ultra Macro: No", 0x99000000);
        macroButton.setOnClickListener(v -> {
            if (busy || recording || videoMode) return;
            macro = !macro;
            macroButton.setText(macro ? "🌸 Ultra Macro: Sí" : "🌸 Ultra Macro: No");
            macroButton.setBackground(round(macro ? 0xff00a86b : 0x99000000, dp(30)));
            closeCamera();
            openCamera();
        });
        tools.addView(macroButton);
        tools.addView(live);
        tools.addView(quality);
        tools.addView(bar0, new LinearLayout.LayoutParams(dp(220), -2));
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        alp.topMargin = dp(84);
        root.addView(tools, alp);
        countdown = new TextView(this);
        countdown.setTextColor(Color.WHITE);
        countdown.setTextSize(120);
        countdown.setShadowLayer(20, 0, 0, 0xffff2d95);
        root.addView(countdown, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(0, dp(10), 0, dp(24));
        panel.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xee1a0533, 0x00000000}));

        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        for (int i = 0; i < NAMES.length; i++) {
            final int n = i;
            TextView chip = pill(NAMES[i], 0x66000000);
            chip.setOnClickListener(v -> setFilter(n));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
            clp.setMargins(dp(5), 0, dp(5), 0);
            row.addView(chip, clp);
            chips.add(chip);
        }
        scroll.addView(row);
        panel.addView(scroll);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        thumb = pill("🖼️", 0x66000000);
        thumb.setTextSize(24);
        timer = pill("⏱ No", 0x66000000);
        shutter = new Shutter();
        mode = new Button(this);
        mode.setText("🎬");
        mode.setTextSize(22);
        mode.setBackground(round(0x66000000, dp(30)));
        bar.addView(cell(thumb), new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(cell(timer), new LinearLayout.LayoutParams(0, -2, 1));
        bar.addView(shutter, new LinearLayout.LayoutParams(dp(92), dp(92)));
        bar.addView(cell(mode), new LinearLayout.LayoutParams(0, -2, 2));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
        blp.topMargin = dp(14);
        panel.addView(bar, blp);
        root.addView(panel, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));
        setContentView(root);
        setFilter(0);

        shutter.setOnClickListener(v -> {
            v.animate().scaleX(.85f).scaleY(.85f).setDuration(80)
                    .withEndAction(() -> v.animate().scaleX(1).scaleY(1).setDuration(120));
            if (videoMode) {
                sound.play(recording ? MediaActionSound.STOP_VIDEO_RECORDING : MediaActionSound.START_VIDEO_RECORDING);
                if (recording) stopVideo(true);
                else startVideo();
            } else if (!busy) {
                count(delay);
            }
        });
        mode.setOnClickListener(v -> {
            if (busy || recording) return;
            videoMode = !videoMode;
            mode.setText(videoMode ? "📷" : "🎬");
            shutter.invalidate();
            quality.setVisibility(videoMode ? View.VISIBLE : View.GONE);
            macroButton.setVisibility(videoMode ? View.GONE : View.VISIBLE);
            updateLive();
            closeCamera();
            openCamera();
        });
        timer.setOnClickListener(v -> {
            delay = delay == 0 ? 3 : delay == 3 ? 10 : 0;
            timer.setText(delay == 0 ? "⏱ No" : "⏱ " + delay + "s");
        });
        thumb.setOnClickListener(v -> {
            if (lastPhoto == null) return;
            Intent see = new Intent(Intent.ACTION_VIEW).setDataAndType(lastPhoto, "image/jpeg")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            try { startActivity(see); } catch (Exception e) { say("Abre la galería para verla"); }
        });
        view.setOnTouchListener((v, e) -> {
            if (e.getAction() == MotionEvent.ACTION_DOWN && !busy && !videoMode) {
                ring.show(e.getX() + holder.getLeft(), e.getY() + holder.getTop());
                focus(e.getX() / v.getWidth(), e.getY() / v.getHeight(), null);
            }
            return true;
        });
        manager = (CameraManager) getSystemService(CAMERA_SERVICE);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, 1);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable round(int color, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(radius);
        return g;
    }

    private TextView pill(String text, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(15);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(8), dp(14), dp(8));
        t.setBackground(round(color, dp(30)));
        return t;
    }

    private View cell(View child) {
        FrameLayout f = new FrameLayout(this);
        f.addView(child, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        return f;
    }

    private void updateLive() {
        if (gl != null) {
            gl.strength = enhance ? strength : 0;
            gl.filter = FILTERS[filter];
        }
        if (Build.VERSION.SDK_INT >= 33) {
            Live.apply(holder, holder.getWidth(), holder.getHeight(), enhance ? strength : 0);
        } else if (enhance) {
            say("La vista en vivo necesita Android 13; la mejora sí se aplica a la foto");
        }
    }

    private void setFilter(int n) {
        if (busy) return;
        filter = n;
        for (int i = 0; i < chips.size(); i++)
            chips.get(i).setBackground(round(i == n ? 0xffff2d95 : 0x66000000, dp(30)));
        Paint paint = new Paint();
        if (FILTERS[n] != null) paint.setColorFilter(new ColorMatrixColorFilter(FILTERS[n]));
        view.setLayerType(View.LAYER_TYPE_HARDWARE, paint);
        if (gl != null) gl.filter = FILTERS[n];
    }

    private void count(int seconds) {
        busy = true;
        shutter.setEnabled(false);
        if (seconds == 0) {
            countdown.setText("");
            busy = false;
            takePhoto();
            return;
        }
        countdown.setText(String.valueOf(seconds));
        countdown.setScaleX(1.6f);
        countdown.setScaleY(1.6f);
        countdown.animate().scaleX(1).scaleY(1).setDuration(400);
        ui.postDelayed(counting = () -> count(seconds - 1), 1000);
    }

    private Runnable counting;

    /** Enfoca en el punto tocado (0..1 de la vista) y avisa cuando queda fijo. */
    private void focus(float x, float y, Runnable done) {
        if (session == null || camera == null) return;
        try {
            CaptureRequest.Builder r = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            r.addTarget(previewSurface);
            r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            if (x >= 0 && active != null) {
                int size = active.width() / 10;
                int sx = (int) (y * active.width()) - size / 2;
                int sy = (int) ((1 - x) * active.height()) - size / 2;
                sx = Math.max(0, Math.min(active.width() - size, sx));
                sy = Math.max(0, Math.min(active.height() - size, sy));
                MeteringRectangle[] area = {new MeteringRectangle(sx, sy, size, size, 999)};
                r.set(CaptureRequest.CONTROL_AF_REGIONS, area);
                r.set(CaptureRequest.CONTROL_AE_REGIONS, area);
            }
            afterFocus = null;
            session.stopRepeating();
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_CANCEL);
            session.capture(r.build(), null, ui);
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_IDLE);
            session.setRepeatingRequest(r.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest q, TotalCaptureResult result) {
                    Integer state = result.get(CaptureResult.CONTROL_AF_STATE);
                    if (state != null && (state == CaptureResult.CONTROL_AF_STATE_FOCUSED_LOCKED
                            || state == CaptureResult.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED)) runFocused();
                }
            }, ui);
            afterFocus = done;
            r.set(CaptureRequest.CONTROL_AF_TRIGGER, CaptureRequest.CONTROL_AF_TRIGGER_START);
            session.capture(r.build(), null, ui);
            if (done != null) ui.postDelayed(this::runFocused, 1500);
        } catch (Exception e) {
            if (done != null) done.run();
        }
    }

    private void runFocused() {
        Runnable r = afterFocus;
        afterFocus = null;
        if (r != null) r.run();
    }

    private class Shutter extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Shutter() { super(MainActivity.this); }

        @Override
        protected void onDraw(Canvas c) {
            float m = getWidth() / 2f;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(m * .13f);
            paint.setShader(new SweepGradient(m, m, new int[]{0xffff2d95, 0xffffc400, 0xff00e5ff, 0xff8a2bff, 0xffff2d95}, null));
            c.drawCircle(m, m, m * .88f, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(videoMode ? 0xffff1744 : Color.WHITE);
            paint.setAlpha(isEnabled() ? 255 : 90);
            if (recording) c.drawRoundRect(m * .65f, m * .65f, m * 1.35f, m * 1.35f, m * .1f, m * .1f, paint);
            else c.drawCircle(m, m, m * .68f, paint);
        }
    }

    private class FocusRing extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float x, y;

        FocusRing() {
            super(MainActivity.this);
            setAlpha(0);
        }

        void show(float px, float py) {
            x = px;
            y = py;
            animate().cancel();
            setAlpha(1);
            invalidate();
            animate().alpha(0).setStartDelay(900).setDuration(300);
        }

        @Override
        protected void onDraw(Canvas c) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dp(3));
            paint.setColor(0xffffc400);
            c.drawCircle(x, y, dp(34), paint);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        thread = new HandlerThread("camara");
        thread.start();
        bg = new Handler(thread.getLooper());
        openCamera();
    }

    @Override
    protected void onPause() {
        if (counting != null) {
            ui.removeCallbacks(counting);
            counting = null;
            if (!capturing) {
                busy = false;
                shutter.setEnabled(true);
                countdown.setText("");
            }
        }
        afterFocus = null;
        if (recording) stopVideo(false);
        closeCamera();
        thread.quitSafely();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        openCamera();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture s, int w, int h) { openCamera(); }
    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture s, int w, int h) { }
    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture s) { return true; }
    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture s) { }

    private void say(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    private void openCamera() {
        if (camera != null || !view.isAvailable() || bg == null
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            for (String id : manager.getCameraIdList()) {
                Integer facing = manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                    cameraId = id;
                    break;
                }
            }
            lens = "";
            if (macro && !videoMode) {
                String found = findMacroCamera(cameraId);
                lens = found != null ? "🌸 Lente macro" : "🌸 Macro con la cámara principal";
                if (found != null) cameraId = found;
            }
            CameraCharacteristics c = manager.getCameraCharacteristics(cameraId);
            if (!lens.isEmpty()) {
                Float closest = c.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE);
                if (closest != null && closest > 0) lens += " · mínimo " + Math.round(100 / closest) + " cm";
            }
            flashEv = 0;
            android.util.Rational step = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP);
            Range<Integer> evRange = c.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE);
            if (step != null && evRange != null && step.floatValue() > 0)
                flashEv = evRange.clamp(Math.round(-1.3f / step.floatValue()));
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            active = c.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE);
            Range<Integer>[] ranges = c.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            range60 = new Range<>(60, 60);
            boolean exact = false;
            for (Range<Integer> range : ranges) {
                if (range.getUpper() == 60 && !exact) range60 = range;
                if (range.getUpper() == 60 && range.getLower() == 60) exact = true;
            }
            String fast = "no";
            try {
                fast = Arrays.toString(map.getHighSpeedVideoFpsRangesFor(new Size(1920, 1080)));
            } catch (IllegalArgumentException ignored) { }
            info60 = "Normal: " + Arrays.toString(ranges) + "\nRápida 1080p: " + fast;
            hasFlash = Boolean.TRUE.equals(c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE));
            photoSize = new Size(640, 480);
            // el menor suavizado que permita la cámara: MINIMAL, si no OFF
            int[] modes = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES);
            if (modes != null) {
                List<Integer> available = new ArrayList<>();
                for (int n : modes) available.add(n);
                if (available.contains(CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL))
                    noiseMode = CaptureRequest.NOISE_REDUCTION_MODE_MINIMAL;
                else if (available.contains(CaptureRequest.NOISE_REDUCTION_MODE_OFF))
                    noiseMode = CaptureRequest.NOISE_REDUCTION_MODE_OFF;
            }
            // la foto más grande en 4:3 (encuadre completo del sensor)
            List<Size> sizes = new ArrayList<>(Arrays.asList(map.getOutputSizes(ImageFormat.JPEG)));
            Size[] extra = map.getHighResolutionOutputSizes(ImageFormat.JPEG);
            if (extra != null) sizes.addAll(Arrays.asList(extra));
            long bestScore = 0;
            for (Size s : sizes) {
                long score = (long) s.getWidth() * s.getHeight();
                if (s.getWidth() * 3 == s.getHeight() * 4) score += 1L << 40;
                if (score > bestScore) { bestScore = score; photoSize = s; }
            }
            int pw = videoMode ? 1920 : 1440, ph = 1080;
            view.getSurfaceTexture().setDefaultBufferSize(pw, ph);
            int screen = getResources().getDisplayMetrics().widthPixels;
            holder.setLayoutParams(new FrameLayout.LayoutParams(screen, screen * pw / ph, Gravity.CENTER));
            previewSurface = new Surface(view.getSurfaceTexture());
            manager.openCamera(cameraId, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice d) {
                    camera = d;
                    startPreview();
                }
                @Override
                public void onDisconnected(CameraDevice d) { d.close(); camera = null; }
                @Override
                public void onError(CameraDevice d, int e) { d.close(); camera = null; say("Error de cámara " + e); }
            }, new Handler(Looper.getMainLooper()));
        } catch (Exception e) {
            say("No se pudo abrir la cámara: " + e.getMessage());
        }
    }

    /** Busca el lente macro (trasero, unos 5 MP). Xiaomi a veces no lo lista, así que se prueban más números. */
    private String findMacroCamera(String main) {
        for (int i = 0; i < 10; i++) {
            String id = String.valueOf(i);
            if (id.equals(main)) continue;
            try {
                CameraCharacteristics c = manager.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                Size size = c.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE);
                long pixels = (long) size.getWidth() * size.getHeight();
                if (pixels > 4_000_000 && pixels < 6_500_000) return id;
            } catch (Exception ignored) { }
        }
        return null;
    }

    private void startPreview() {
        if (camera == null) return;
        List<Surface> outputs = new ArrayList<>();
        outputs.add(previewSurface);
        if (!videoMode) {
            if (reader != null) reader.close();
            reader = ImageReader.newInstance(photoSize.getWidth(), photoSize.getHeight(),
                    ImageFormat.JPEG, FRAMES + 1);
            reader.setOnImageAvailableListener(this::onFrame, bg);
            outputs.add(reader.getSurface());
        }
        createSession(outputs, videoMode ? CameraDevice.TEMPLATE_RECORD : CameraDevice.TEMPLATE_PREVIEW, null);
    }

    private void createSession(List<Surface> outputs, int template, Runnable ready) {
        try {
            CameraCaptureSession.StateCallback callback = new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (camera == null) return;
                    session = s;
                    try {
                        CaptureRequest.Builder r = camera.createCaptureRequest(template);
                        r.addTarget(previewSurface);
                        if (ready != null) r.addTarget(outputs.get(1));
                        if (videoMode && flashMode != 0)
                            r.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_TORCH);
                        if (videoMode && fps60)
                            r.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range60);
                        r.set(CaptureRequest.CONTROL_AF_MODE, videoMode
                                ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                                : CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        s.setRepeatingRequest(r.build(), null, bg);
                        if (ready != null) ready.run();
                        else if (!videoMode) say((lens.isEmpty() ? "📸 " : lens + "\n") + photoSize + " · toca para enfocar");
                        else say(fps60 ? "🎬 1080p · 60 fps\n" + info60 : "🎬 4K · 30 fps");
                    } catch (Exception e) {
                        say("Error: " + e.getMessage());
                    }
                }
                @Override
                public void onConfigureFailed(CameraCaptureSession s) { say("Configuración no soportada"); }
            };
            List<OutputConfiguration> configs = new ArrayList<>();
            for (Surface surface : outputs) configs.add(new OutputConfiguration(surface));
            SessionConfiguration config = new SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR, configs, ui::post, callback);
            if (videoMode && fps60) {
                CaptureRequest.Builder params = camera.createCaptureRequest(CameraDevice.TEMPLATE_RECORD);
                params.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range60);
                config.setSessionParameters(params.build());
            }
            camera.createCaptureSession(config);
        } catch (Exception e) {
            say("Error: " + e.getMessage());
        }
    }

    private void takePhoto() {
        counting = null;
        if (busy || session == null || camera == null) {
            shutter.setEnabled(true);
            return;
        }
        busy = true;
        shutter.setEnabled(false);
        shutter.invalidate();
        received = 0;
        say("🎯 Enfocando…");
        focus(-1, -1, () -> {
            if (flashMode != 0 && hasFlash) precapture();
            else burst();
        });
    }

    /** Destello de medición: la cámara calcula la exposición antes del disparo con flash. */
    private void precapture() {
        if (session == null || camera == null) {
            finishPhoto("Foto cancelada");
            return;
        }
        try {
            CaptureRequest.Builder r = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            r.addTarget(previewSurface);
            r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            r.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
            r.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, flashEv);
            boolean[] fired = {false, false}; // ya midiendo, ya disparado
            Runnable shoot = () -> {
                if (fired[1]) return;
                fired[1] = true;
                burst();
            };
            session.setRepeatingRequest(r.build(), new CameraCaptureSession.CaptureCallback() {
                @Override
                public void onCaptureCompleted(CameraCaptureSession cs, CaptureRequest q, TotalCaptureResult result) {
                    Integer state = result.get(CaptureResult.CONTROL_AE_STATE);
                    if (state == null) return;
                    if (state == CaptureResult.CONTROL_AE_STATE_PRECAPTURE) fired[0] = true;
                    else if (fired[0]) shoot.run();
                }
            }, ui);
            r.set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER_START);
            session.capture(r.build(), null, ui);
            ui.postDelayed(shoot, 2500);
        } catch (Exception e) {
            finishPhoto("Error del flash: " + e);
        }
    }

    private void burst() {
        if (session == null || camera == null) {
            finishPhoto("Foto cancelada");
            return;
        }
        say("✋ No muevas el celular…");
        try {
            capturing = true;
            best = null;
            CaptureRequest.Builder r = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            r.addTarget(reader.getSurface());
            // AF en AUTO: conserva el enfoque fijado
            r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO);
            r.set(CaptureRequest.NOISE_REDUCTION_MODE, noiseMode);
            r.set(CaptureRequest.JPEG_QUALITY, (byte) 100);
            r.set(CaptureRequest.JPEG_ORIENTATION, 0);
            r.set(CaptureRequest.EDGE_MODE, CaptureRequest.EDGE_MODE_FAST);
            boolean withFlash = flashMode != 0 && hasFlash;
            if (withFlash) {
                r.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH);
                r.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, flashEv);
            }
            expected = withFlash ? 1 : FRAMES;
            List<CaptureRequest> shots = new ArrayList<>();
            for (int i = 0; i < expected; i++) shots.add(r.build());
            sound.play(MediaActionSound.SHUTTER_CLICK);
            flash.setAlpha(.8f);
            flash.animate().alpha(0).setDuration(250);
            session.captureBurst(shots, null, bg);
        } catch (Throwable e) {
            finishPhoto("Error: " + e);
        }
    }

    /** Se toman 3 fotos y se guarda la de más detalle (el JPEG más grande). */
    private void onFrame(ImageReader source) {
        try (Image image = source.acquireNextImage()) {
            if (image == null || !busy || !capturing) return;
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            byte[] data = new byte[buffer.remaining()];
            buffer.get(data);
            if (best == null || data.length > best.length) best = data;
            received++;
        } catch (Throwable e) {
            finishPhoto("Error: " + e);
            return;
        }
        if (received == expected) save();
    }

    private Uri newFile(Uri collection, String name, String mime, String folder) {
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        v.put(MediaStore.MediaColumns.RELATIVE_PATH, folder + "/UltraCam");
        return getContentResolver().insert(collection, v);
    }

    private void save() {
        try {
            say("💾 Guardando…");
            long t = System.currentTimeMillis();
            int orientation = sensorOrientation == 270 ? 8 : 6;
            float[] m = FILTERS[filter];
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inMutable = true;
            Bitmap bmp = BitmapFactory.decodeByteArray(best, 0, best.length, opts);
            float amount = enhance ? strength : 0;
            if (m != null) {
                Bitmap colored = Bitmap.createBitmap(bmp.getWidth(), bmp.getHeight(), Bitmap.Config.ARGB_8888);
                Paint paint = new Paint();
                paint.setColorFilter(new ColorMatrixColorFilter(m));
                new Canvas(colored).drawBitmap(bmp, 0, 0, paint);
                bmp.recycle();
                bmp = colored;
            }

            if (amount > 0) {
                say("✨ Aplicando la mejora…");
                Bitmap target = bmp;
                int width = bmp.getWidth();
                Enhancer.apply(new Enhancer.Image() {
                    @Override
                    public void get(int y, int[] row) { target.getPixels(row, 0, width, 0, y, width, 1); }
                    @Override
                    public void set(int y, int[] row) { target.setPixels(row, 0, width, 0, y, width, 1); }
                }, width, bmp.getHeight(), amount);
                // copia sin retocar, para comparar
                Uri raw = newFile(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "ULTRA_" + t + "_original.jpg", "image/jpeg", "Pictures");
                try (OutputStream os = getContentResolver().openOutputStream(raw)) {
                    os.write(best);
                }
                try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(raw, "rw")) {
                    ExifInterface exif = new ExifInterface(fd.getFileDescriptor());
                    exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientation));
                    exif.saveAttributes();
                }
            }

            if (flashMode == 2) bmp = cyberShot(bmp, orientation);

            // sin filtro ni mejora se guarda tal cual la entrega la cámara
            Uri jpg = newFile(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "ULTRA_" + t + ".jpg", "image/jpeg", "Pictures");
            try (OutputStream os = getContentResolver().openOutputStream(jpg)) {
                if (m == null && amount == 0 && flashMode != 2) os.write(best);
                else bmp.compress(Bitmap.CompressFormat.JPEG, 98, os);
            }
            best = null;
            try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(jpg, "rw")) {
                ExifInterface exif = new ExifInterface(fd.getFileDescriptor());
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientation));
                exif.saveAttributes();
            }

            bmp.recycle();
            lastPhoto = jpg;
            String message = "🎉 ¡Lista! Toca 🖼️ para verla";
            finishPhoto(message);
        } catch (Throwable e) {
            finishPhoto("Error al guardar: " + e);
        }
    }

    /** Acabado de compacta con flash: más contraste, blancos fríos, bordes oscuros y fecha. */
    private Bitmap cyberShot(Bitmap src, int orientation) {
        int w = src.getWidth(), h = src.getHeight();
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        ColorMatrix look = new ColorMatrix();
        look.setSaturation(1.15f);
        look.postConcat(new ColorMatrix(new float[]{
                1.16f, 0, 0, 0, -16,  0, 1.17f, 0, 0, -16,  0, 0, 1.21f, 0, -16,  0, 0, 0, 1, 0}));
        paint.setColorFilter(new ColorMatrixColorFilter(look));
        c.drawBitmap(src, 0, 0, paint);
        src.recycle();

        paint.setColorFilter(null);
        paint.setShader(new RadialGradient(w / 2f, h / 2f, (float) Math.hypot(w, h) / 2f,
                new int[]{0, 0, 0xb0000000}, new float[]{0, .42f, 1}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, paint);
        paint.setShader(null);

        // la foto se guarda girada: se dibuja la fecha en la esquina de la vista vertical
        if (orientation == 6) {
            c.translate(0, h);
            c.rotate(-90);
        } else {
            c.translate(w, 0);
            c.rotate(90);
        }
        paint.setColor(0xffff8a1f);
        paint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        paint.setTextSize(h * .045f);
        paint.setTextAlign(Paint.Align.RIGHT);
        paint.setShadowLayer(h * .004f, 0, 0, 0xaa000000);
        String date = new SimpleDateFormat("''yy MM dd", Locale.US).format(new Date());
        c.drawText(date, h - h * .05f, w - h * .05f, paint);
        return out;
    }

    private void finishPhoto(String message) {
        capturing = false;
        best = null;
        busy = false;
        say(message);
        runOnUiThread(() -> {
            shutter.setEnabled(true);
            shutter.invalidate();
            // volver al enfoque continuo
            if (session != null && camera != null && !videoMode) {
                try {
                    CaptureRequest.Builder r = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                    r.addTarget(previewSurface);
                    r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                    session.setRepeatingRequest(r.build(), null, ui);
                } catch (Exception ignored) { }
            }
        });
    }

    private void startVideo() {
        if (camera == null || session == null) return;
        try {
            long t = System.currentTimeMillis();
            videoUri = newFile(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "VID_" + t + ".mp4", "video/mp4", "Movies");
            videoFile = getContentResolver().openFileDescriptor(videoUri, "rw");
            boolean audio = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
            recorder = new MediaRecorder();
            if (audio) recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
            recorder.setVideoSource(MediaRecorder.VideoSource.SURFACE);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setOutputFile(videoFile.getFileDescriptor());
            recorder.setVideoSize(fps60 ? 1920 : 3840, fps60 ? 1080 : 2160);
            recorder.setVideoFrameRate(fps60 ? 60 : 30);
            recorder.setVideoEncodingBitRate(fps60 ? 40_000_000 : 80_000_000);
            recorder.setVideoEncoder(MediaRecorder.VideoEncoder.HEVC);
            if (audio) {
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
                recorder.setAudioEncodingBitRate(256_000);
                recorder.setAudioSamplingRate(48_000);
            }
            recorder.setOrientationHint(sensorOrientation);
            recorder.prepare();
            session.close();
            recording = true;
            shutter.invalidate();
            // con mejora o filtro, los cuadros pasan por la GPU antes de grabarse
            Surface target = recorder.getSurface();
            if (enhance || FILTERS[filter] != null) {
                gl = new VideoGL(target, sensorOrientation, fps60 ? 1920 : 3840, fps60 ? 1080 : 2160);
                updateLive();
                target = gl.input;
            }
            createSession(Arrays.asList(previewSurface, target), CameraDevice.TEMPLATE_RECORD, () -> {
                recorder.start();
                if (gl != null) gl.recording = true;
                say(fps60 ? "● Grabando 1080p 60" : "● Grabando 4K");
            });
        } catch (Exception e) {
            say("No se pudo grabar: " + e.getMessage());
            stopVideo(true);
        }
    }

    private void stopVideo(boolean restart) {
        recording = false;
        shutter.invalidate();
        boolean ok = true;
        if (gl != null) {
            gl.release();
            gl = null;
        }
        try {
            recorder.stop();
        } catch (Exception e) {
            ok = false;
        }
        if (recorder != null) recorder.release();
        recorder = null;
        try {
            if (videoFile != null) videoFile.close();
        } catch (Exception ignored) { }
        videoFile = null;
        if (!ok && videoUri != null) getContentResolver().delete(videoUri, null, null);
        String real = ok ? measure(videoUri) : null;
        if (restart) {
            if (session != null) session.close();
            startPreview();
            // después de que la vista previa escriba su propio mensaje
            if (real != null) ui.postDelayed(() -> say(real), 900);
        }
    }

    private String measure(Uri uri) {
        try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(uri, "r")) {
            MediaMetadataRetriever info = new MediaMetadataRetriever();
            try {
                info.setDataSource(fd.getFileDescriptor());
                int frames = Integer.parseInt(info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT));
                long ms = Long.parseLong(info.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
                return "🎞 Video guardado: " + Math.round(frames * 1000f / ms) + " fps reales";
            } finally {
                info.release();
            }
        } catch (Exception e) {
            return "Video guardado";
        }
    }

    private void closeCamera() {
        if (session != null) session.close();
        session = null;
        if (camera != null) camera.close();
        camera = null;
        // si hay una foto procesándose, el lector se reemplaza en la próxima vista previa
        if (!busy && reader != null) {
            reader.close();
            reader = null;
        }
    }
}
