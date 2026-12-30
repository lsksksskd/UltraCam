package com.ultracam;

import android.Manifest;
import android.app.Activity;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.*;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.ExifInterface;
import android.media.Image;
import android.media.ImageReader;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.*;
import android.provider.MediaStore;
import android.util.Size;
import android.view.*;
import android.widget.*;

import java.io.BufferedOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    private static final int FRAMES = 8;

    private TextureView view;
    private TextView status;
    private Button shoot, mode;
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
    private Processor processor;
    private int received;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        FrameLayout root = new FrameLayout(this);
        view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        root.addView(view, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        status = new TextView(this);
        status.setTextColor(0xffffffff);
        status.setShadowLayer(4, 0, 0, 0xff000000);
        status.setPadding(40, 80, 40, 0);
        root.addView(status);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER);
        mode = new Button(this);
        mode.setText("Modo video");
        shoot = new Button(this);
        shoot.setText("FOTO ULTRA");
        bar.addView(mode);
        bar.addView(shoot);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        lp.bottomMargin = 80;
        root.addView(bar, lp);
        setContentView(root);

        shoot.setOnClickListener(v -> {
            if (!videoMode) takePhoto();
            else if (recording) stopVideo(true);
            else startVideo();
        });
        mode.setOnClickListener(v -> {
            if (busy || recording) return;
            videoMode = !videoMode;
            mode.setText(videoMode ? "Modo foto" : "Modo video");
            shoot.setText(videoMode ? "GRABAR 4K" : "FOTO ULTRA");
            closeCamera();
            openCamera();
        });
        manager = (CameraManager) getSystemService(CAMERA_SERVICE);
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO}, 1);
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
            CameraCharacteristics c = manager.getCameraCharacteristics(cameraId);
            sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION);
            StreamConfigurationMap map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            photoSize = new Size(640, 480);
            for (Size s : map.getOutputSizes(ImageFormat.YUV_420_888)) {
                if ((long) s.getWidth() * s.getHeight() > (long) photoSize.getWidth() * photoSize.getHeight()) photoSize = s;
            }
            int pw = videoMode ? 1920 : 1440, ph = 1080;
            view.getSurfaceTexture().setDefaultBufferSize(pw, ph);
            int screen = getResources().getDisplayMetrics().widthPixels;
            view.setLayoutParams(new FrameLayout.LayoutParams(screen, screen * pw / ph, Gravity.CENTER));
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

    private void startPreview() {
        if (camera == null) return;
        List<Surface> outputs = new ArrayList<>();
        outputs.add(previewSurface);
        if (!videoMode) {
            if (reader != null) reader.close();
            reader = ImageReader.newInstance(photoSize.getWidth(), photoSize.getHeight(),
                    ImageFormat.YUV_420_888, FRAMES + 1);
            reader.setOnImageAvailableListener(this::onFrame, bg);
            outputs.add(reader.getSurface());
        }
        createSession(outputs, CameraDevice.TEMPLATE_PREVIEW, null);
    }

    private void createSession(List<Surface> outputs, int template, Runnable ready) {
        try {
            camera.createCaptureSession(outputs, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (camera == null) return;
                    session = s;
                    try {
                        CaptureRequest.Builder r = camera.createCaptureRequest(template);
                        r.addTarget(previewSurface);
                        if (ready != null) r.addTarget(outputs.get(1));
                        r.set(CaptureRequest.CONTROL_AF_MODE, videoMode
                                ? CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                                : CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
                        s.setRepeatingRequest(r.build(), null, bg);
                        if (ready != null) ready.run();
                        else if (!videoMode) say("Foto: " + photoSize + "  (" + FRAMES + " tomas)");
                        else say("Video 4K 30 fps");
                    } catch (Exception e) {
                        say("Error: " + e.getMessage());
                    }
                }
                @Override
                public void onConfigureFailed(CameraCaptureSession s) { say("Configuración no soportada"); }
            }, new Handler(Looper.getMainLooper()));
        } catch (Exception e) {
            say("Error: " + e.getMessage());
        }
    }

    private void takePhoto() {
        if (busy || session == null || camera == null) return;
        busy = true;
        shoot.setEnabled(false);
        received = 0;
        say("No muevas el celular…");
        try {
            processor = new Processor(photoSize.getWidth(), photoSize.getHeight());
            CaptureRequest.Builder r = camera.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            r.addTarget(reader.getSurface());
            r.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            r.set(CaptureRequest.NOISE_REDUCTION_MODE, CaptureRequest.NOISE_REDUCTION_MODE_HIGH_QUALITY);
            List<CaptureRequest> burst = new ArrayList<>();
            for (int i = 0; i < FRAMES; i++) burst.add(r.build());
            session.captureBurst(burst, null, bg);
        } catch (Throwable e) {
            finishPhoto("Error: " + e);
        }
    }

    private void onFrame(ImageReader source) {
        try (Image image = source.acquireNextImage()) {
            if (image == null || !busy || processor == null) return;
            int w = image.getWidth(), h = image.getHeight();
            Image.Plane[] p = image.getPlanes();
            processor.add(plane(p[0], w, h), plane(p[1], w / 2, h / 2), plane(p[2], w / 2, h / 2));
            received++;
            say("Capturando " + received + "/" + FRAMES);
        } catch (Throwable e) {
            finishPhoto("Error: " + e);
            return;
        }
        if (received == FRAMES) save();
    }

    private static byte[] plane(Image.Plane p, int w, int h) {
        ByteBuffer b = p.getBuffer();
        byte[] out = new byte[w * h];
        byte[] row = new byte[(w - 1) * p.getPixelStride() + 1];
        for (int y = 0; y < h; y++) {
            b.position(y * p.getRowStride());
            b.get(row, 0, row.length);
            for (int x = 0; x < w; x++) out[y * w + x] = row[x * p.getPixelStride()];
        }
        return out;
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
            say("Ultraprocesando… puede tardar un rato, no cierres la app");
            long t = System.currentTimeMillis();
            int orientation = sensorOrientation == 270 ? 8 : 6;
            // unos 27 MP de salida: un TIFF de unos 160 MB
            float scale = (float) Math.max(1, Math.sqrt(27e6 / ((double) processor.w * processor.h)));

            Uri jpg = newFile(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "ULTRA_" + t + ".jpg", "image/jpeg", "Pictures");
            Bitmap bmp = Bitmap.createBitmap(processor.w, processor.h, Bitmap.Config.ARGB_8888);
            int[] row = new int[processor.w];
            for (int y = 0; y < processor.h; y++) {
                processor.argbRow(y, row);
                bmp.setPixels(row, 0, processor.w, 0, y, processor.w, 1);
            }
            try (OutputStream os = getContentResolver().openOutputStream(jpg)) {
                bmp.compress(Bitmap.CompressFormat.JPEG, 97, os);
            }
            bmp.recycle();
            try (ParcelFileDescriptor fd = getContentResolver().openFileDescriptor(jpg, "rw")) {
                ExifInterface exif = new ExifInterface(fd.getFileDescriptor());
                exif.setAttribute(ExifInterface.TAG_ORIENTATION, String.valueOf(orientation));
                exif.saveAttributes();
            }

            Uri tif = newFile(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "ULTRA_" + t + ".tif", "image/tiff", "Pictures");
            try (OutputStream os = new BufferedOutputStream(getContentResolver().openOutputStream(tif), 1 << 20)) {
                processor.writeTiff(os, scale, orientation);
            }
            finishPhoto("Guardado en Pictures/UltraCam (JPG + TIFF)");
        } catch (Throwable e) {
            finishPhoto("Error al guardar: " + e);
        }
    }

    private void finishPhoto(String message) {
        processor = null;
        busy = false;
        say(message);
        runOnUiThread(() -> shoot.setEnabled(true));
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
            recorder.setVideoSize(3840, 2160);
            recorder.setVideoFrameRate(30);
            recorder.setVideoEncodingBitRate(80_000_000);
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
            shoot.setText("DETENER");
            createSession(Arrays.asList(previewSurface, recorder.getSurface()), CameraDevice.TEMPLATE_RECORD, () -> {
                recorder.start();
                say("● Grabando 4K");
            });
        } catch (Exception e) {
            say("No se pudo grabar: " + e.getMessage());
            stopVideo(true);
        }
    }

    private void stopVideo(boolean restart) {
        recording = false;
        shoot.setText("GRABAR 4K");
        boolean ok = true;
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
        if (restart) {
            if (session != null) session.close();
            startPreview();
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
