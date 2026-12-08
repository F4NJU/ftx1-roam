package fr.ftx1remote;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.Gravity;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.ReaderException;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public final class QrScannerActivity extends Activity implements SurfaceHolder.Callback {
    static final String RESULT = "profile";
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private SurfaceView preview;
    private FrameLayout previewFrame;
    private TextView hint;
    private SurfaceHolder surface;
    private Camera camera;
    private boolean resumed;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(Color.rgb(13, 20, 27));
        layout.setOnApplyWindowInsetsListener((view, insets) -> {
            view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        hint = new TextView(this);
        hint.setText("Cadre le QR code affiché sur le PC.");
        hint.setTextColor(Color.WHITE);
        hint.setTextSize(17);
        hint.setPadding(dp(20), dp(14), dp(20), dp(14));
        layout.addView(hint);
        previewFrame = new FrameLayout(this);
        previewFrame.setBackgroundColor(Color.BLACK);
        preview = new SurfaceView(this);
        previewFrame.addView(preview, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        preview.getHolder().addCallback(this);
        layout.addView(previewFrame, new LinearLayout.LayoutParams(-1, 0, 1));
        Button cancel = new Button(this);
        cancel.setText("Annuler");
        cancel.setAllCaps(false);
        cancel.setOnClickListener(v -> finish());
        layout.addView(cancel, new LinearLayout.LayoutParams(-1, dp(52)));
        setContentView(layout);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        openCamera();
    }

    @Override protected void onPause() {
        resumed = false;
        closeCamera();
        super.onPause();
    }

    @Override protected void onDestroy() {
        decoder.shutdownNow();
        super.onDestroy();
    }

    @Override public void surfaceCreated(SurfaceHolder holder) {
        surface = holder;
        openCamera();
    }

    @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}

    @Override public void surfaceDestroyed(SurfaceHolder holder) {
        surface = null;
        closeCamera();
    }

    private void openCamera() {
        if (!resumed || surface == null || camera != null) return;
        try {
            Camera.CameraInfo info = new Camera.CameraInfo();
            int cameraId = cameraId(info);
            camera = Camera.open(cameraId);
            Camera.Parameters parameters = camera.getParameters();
            Camera.Size size = previewSize(parameters.getSupportedPreviewSizes());
            parameters.setPreviewSize(size.width, size.height);
            if (parameters.getSupportedPreviewFormats().contains(ImageFormat.NV21)) {
                parameters.setPreviewFormat(ImageFormat.NV21);
            }
            List<String> focusModes = parameters.getSupportedFocusModes();
            if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            } else if (focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            }
            camera.setParameters(parameters);
            int orientation = displayOrientation(info);
            camera.setDisplayOrientation(orientation);
            fitPreview(size, orientation);
            camera.setPreviewDisplay(surface);
            camera.startPreview();
            if (Camera.Parameters.FOCUS_MODE_AUTO.equals(parameters.getFocusMode())) {
                camera.autoFocus((success, source) -> {});
            }
            scheduleFrame(camera, size, 90);
        } catch (IOException | RuntimeException error) {
            closeCamera();
            hint.setText("Caméra indisponible. Vérifie que l’appli peut y accéder.");
        }
    }

    private int cameraId(Camera.CameraInfo info) {
        int count = Camera.getNumberOfCameras();
        if (count == 0) throw new IllegalStateException("Caméra absente.");
        for (int id = 0; id < count; id++) {
            Camera.getCameraInfo(id, info);
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return id;
        }
        Camera.getCameraInfo(0, info);
        return 0;
    }

    private Camera.Size previewSize(List<Camera.Size> options) {
        Camera.Size best = options.get(0);
        for (Camera.Size candidate : options) {
            int target = 1280 * 720;
            if (Math.abs(candidate.width * candidate.height - target)
                < Math.abs(best.width * best.height - target)) best = candidate;
        }
        return best;
    }

    private int displayOrientation(Camera.CameraInfo info) {
        int rotation = getWindowManager().getDefaultDisplay().getRotation();
        int degrees = rotation == Surface.ROTATION_90 ? 90 : rotation == Surface.ROTATION_180 ? 180
            : rotation == Surface.ROTATION_270 ? 270 : 0;
        if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            return (360 - (info.orientation + degrees) % 360) % 360;
        }
        return (info.orientation - degrees + 360) % 360;
    }

    private void fitPreview(Camera.Size size, int orientation) {
        boolean vertical = orientation == 90 || orientation == 270;
        int bufferWidth = vertical ? size.height : size.width;
        int bufferHeight = vertical ? size.width : size.height;
        previewFrame.post(() -> {
            double scale = Math.min((double) previewFrame.getWidth() / bufferWidth,
                                    (double) previewFrame.getHeight() / bufferHeight);
            if (scale > 0) {
                preview.setLayoutParams(new FrameLayout.LayoutParams(
                    (int) (scale * bufferWidth), (int) (scale * bufferHeight), Gravity.CENTER));
            }
        });
    }

    private void scheduleFrame(Camera source, Camera.Size size, long delay) {
        preview.postDelayed(() -> {
            if (camera != source || !resumed || decoder.isShutdown()) return;
            source.setOneShotPreviewCallback((data, ignored) -> {
                if (camera != source || decoder.isShutdown()) return;
                decoder.execute(() -> decode(data, source, size));
            });
        }, delay);
    }

    private void decode(byte[] data, Camera source, Camera.Size size) {
        String result = null;
        boolean wrongCode = false;
        if (data != null && data.length >= size.width * size.height) {
            try {
                PlanarYUVLuminanceSource image = new PlanarYUVLuminanceSource(
                    data, size.width, size.height, 0, 0, size.width, size.height, false);
                String text = new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(image))).getText();
                result = PairingProfile.parse(text).encode();
            } catch (ReaderException ignored) {
                // Continue scanning.
            } catch (IllegalArgumentException ignored) {
                wrongCode = true;
            }
        }
        String pairing = result;
        boolean invalid = wrongCode;
        runOnUiThread(() -> {
            if (camera != source || !resumed) return;
            if (pairing != null) {
                setResult(RESULT_OK, new Intent().putExtra(RESULT, pairing));
                finish();
            } else {
                if (invalid) hint.setText("Scanne le QR code de la fenêtre FTX-1 Roam.");
                scheduleFrame(source, size, 110);
            }
        });
    }

    private void closeCamera() {
        if (camera == null) return;
        Camera open = camera;
        camera = null;
        open.setPreviewCallback(null);
        open.release();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
