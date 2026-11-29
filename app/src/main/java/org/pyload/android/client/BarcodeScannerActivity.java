package org.pyload.android.client;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.Ringtone;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.util.Log;
import android.view.View;
import android.widget.ImageButton;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.DecodeHintType;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.NotFoundException;
import com.google.zxing.PlanarYUVLuminanceSource;
import com.google.zxing.Result;
import com.google.zxing.common.HybridBinarizer;

import org.pyload.android.client.models.Server;
import org.pyload.android.client.module.LanguageUtils;
import org.pyload.android.client.module.Utils;

import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class BarcodeScannerActivity extends AppCompatActivity {

    private static final String TAG = "BarcodeScannerActivity";
    public static final String EXTRA_SCANNED_DATA = "scanned_data";
    private static final long INVALID_QR_COOLDOWN_MS = 2000;

    private PreviewView previewView;
    private View viewfinderFrame;
    private TextView textScannerHint;
    private ImageButton btnTorch;

    private ProcessCameraProvider cameraProvider;
    private Camera camera;
    private MultiFormatReader multiFormatReader;
    private ExecutorService cameraExecutor;

    private boolean isScanned = false;
    private boolean isTorchOn = false;
    private long lastInvalidFeedbackTimestamp = 0;

    private ToneGenerator toneGenerator;
    private AudioTrack successAudioTrack;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private final ActivityResultLauncher<String> requestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                if (isGranted) {
                    startCamera();
                } else {
                    finish();
                }
            });

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(LanguageUtils.attachBaseContext(newBase));
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_barcode_scanner);

        previewView = findViewById(R.id.preview_view);
        viewfinderFrame = findViewById(R.id.viewfinder_frame);
        textScannerHint = findViewById(R.id.text_scanner_hint);
        ImageButton btnBack = findViewById(R.id.btn_back);
        btnTorch = findViewById(R.id.btn_torch);

        if (btnBack != null) {
            btnBack.setOnClickListener(v -> finish());
        }

        if (btnTorch != null) {
            btnTorch.setOnClickListener(v -> toggleTorch());
        }

        try {
            toneGenerator = new ToneGenerator(AudioManager.STREAM_MUSIC, 85);
        } catch (Exception e) {
            Log.w(TAG, "ToneGenerator could not be created", e);
        }

        initSuccessAudioTrack();

        multiFormatReader = new MultiFormatReader();
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(com.google.zxing.BarcodeFormat.QR_CODE));
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        multiFormatReader.setHints(hints);

        cameraExecutor = Executors.newSingleThreadExecutor();

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera();
        } else {
            requestPermissionLauncher.launch(Manifest.permission.CAMERA);
        }
    }

    private void toggleTorch() {
        if (camera != null && camera.getCameraInfo().hasFlashUnit()) {
            isTorchOn = !isTorchOn;
            camera.getCameraControl().enableTorch(isTorchOn);
            if (btnTorch != null) {
                btnTorch.setImageResource(isTorchOn ? R.drawable.ic_flash_on : R.drawable.ic_flash_off);
            }
        }
    }

    private void startCamera() {
        ListenableFuture<ProcessCameraProvider> cameraProviderFuture = ProcessCameraProvider.getInstance(this);
        cameraProviderFuture.addListener(() -> {
            try {
                cameraProvider = cameraProviderFuture.get();
                bindCameraUseCases();
            } catch (ExecutionException | InterruptedException e) {
                Log.e(TAG, "Error starting camera", e);
            }
        }, ContextCompat.getMainExecutor(this));
    }

    private void bindCameraUseCases() {
        if (cameraProvider == null) return;

        Preview preview = new Preview.Builder().build();
        preview.setSurfaceProvider(previewView.getSurfaceProvider());

        ImageAnalysis imageAnalysis = new ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build();

        imageAnalysis.setAnalyzer(cameraExecutor, this::processImageProxy);

        CameraSelector cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA;

        try {
            cameraProvider.unbindAll();
            camera = cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageAnalysis);
        } catch (Exception e) {
            Log.e(TAG, "Use case binding failed", e);
        }
    }

    private void processImageProxy(ImageProxy imageProxy) {
        if (isScanned) {
            imageProxy.close();
            return;
        }

        try {
            ImageProxy.PlaneProxy[] planes = imageProxy.getPlanes();
            if (planes == null || planes.length == 0) {
                return;
            }

            ImageProxy.PlaneProxy yPlane = planes[0];
            ByteBuffer yBuffer = yPlane.getBuffer();
            int rowStride = yPlane.getRowStride();
            int pixelStride = yPlane.getPixelStride();
            int width = imageProxy.getWidth();
            int height = imageProxy.getHeight();

            byte[] yBytes = extractYData(yBuffer, rowStride, pixelStride, width, height);

            int rotationDegrees = imageProxy.getImageInfo().getRotationDegrees();
            byte[] rotatedBytes = yBytes;
            int rotatedWidth = width;
            int rotatedHeight = height;

            if (rotationDegrees == 90) {
                rotatedBytes = rotate90(yBytes, width, height);
                rotatedWidth = height;
                rotatedHeight = width;
            } else if (rotationDegrees == 180) {
                rotatedBytes = rotate180(yBytes, width, height);
            } else if (rotationDegrees == 270) {
                rotatedBytes = rotate270(yBytes, width, height);
                rotatedWidth = height;
                rotatedHeight = width;
            }

            PlanarYUVLuminanceSource source = new PlanarYUVLuminanceSource(
                    rotatedBytes,
                    rotatedWidth,
                    rotatedHeight,
                    0,
                    0,
                    rotatedWidth,
                    rotatedHeight,
                    false
            );

            BinaryBitmap binaryBitmap = new BinaryBitmap(new HybridBinarizer(source));
            Result result = multiFormatReader.decodeWithState(binaryBitmap);
            if (result != null && result.getText() != null && !result.getText().trim().isEmpty()) {
                handleScannedData(result.getText().trim());
            }
        } catch (NotFoundException ignored) {
            // Normal: frame does not contain a QR code
        } catch (Exception e) {
            Log.e(TAG, "Error analyzing image", e);
        } finally {
            multiFormatReader.reset();
            imageProxy.close();
        }
    }

    private byte[] extractYData(ByteBuffer buffer, int rowStride, int pixelStride, int width, int height) {
        byte[] yData = new byte[width * height];
        int pos = 0;
        int originalPosition = buffer.position();
        try {
            if (rowStride == width && pixelStride == 1) {
                buffer.get(yData, 0, width * height);
            } else {
                for (int row = 0; row < height; row++) {
                    buffer.position(originalPosition + row * rowStride);
                    if (pixelStride == 1) {
                        buffer.get(yData, pos, width);
                        pos += width;
                    } else {
                        for (int col = 0; col < width; col++) {
                            yData[pos++] = buffer.get(originalPosition + row * rowStride + col * pixelStride);
                        }
                    }
                }
            }
        } finally {
            buffer.position(originalPosition);
        }
        return yData;
    }

    private byte[] rotate90(byte[] data, int width, int height) {
        byte[] rotated = new byte[data.length];
        int i = 0;
        for (int x = 0; x < width; x++) {
            for (int y = height - 1; y >= 0; y--) {
                rotated[i++] = data[y * width + x];
            }
        }
        return rotated;
    }

    private byte[] rotate180(byte[] data, int width, int height) {
        byte[] rotated = new byte[data.length];
        for (int i = 0; i < data.length; i++) {
            rotated[data.length - 1 - i] = data[i];
        }
        return rotated;
    }

    private byte[] rotate270(byte[] data, int width, int height) {
        byte[] rotated = new byte[data.length];
        int i = 0;
        for (int x = width - 1; x >= 0; x--) {
            for (int y = 0; y < height; y++) {
                rotated[i++] = data[y * width + x];
            }
        }
        return rotated;
    }

    private synchronized void handleScannedData(String rawValue) {
        if (isScanned || rawValue == null || rawValue.isEmpty()) return;

        Server server = Utils.parsePyloadServerQr(rawValue);
        if (server != null) {
            isScanned = true;
            playSuccessFeedbackTone();
            vibrateSuccessFeedback();

            Intent resultIntent = new Intent();
            resultIntent.putExtra(EXTRA_SCANNED_DATA, rawValue);
            setResult(RESULT_OK, resultIntent);
            mainHandler.postDelayed(this::finish, 150);
        } else {
            long now = System.currentTimeMillis();
            if (now - lastInvalidFeedbackTimestamp > INVALID_QR_COOLDOWN_MS) {
                lastInvalidFeedbackTimestamp = now;
                mainHandler.post(this::triggerInvalidQrFeedback);
            }
        }
    }

    private void triggerInvalidQrFeedback() {
        if (isFinishing() || isDestroyed()) return;

        // Visual flash (red viewfinder frame) & hint update
        if (viewfinderFrame != null) {
            viewfinderFrame.setBackgroundResource(R.drawable.scanner_viewfinder_frame_error);
        }
        if (textScannerHint != null) {
            textScannerHint.setText(R.string.invalid_qr_code);
        }

        // Audio beep
        playInvalidFeedbackTone();

        // Short double-tap vibration
        vibrateInvalidFeedback();

        // Revert frame and hint after 1.2s
        mainHandler.postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) {
                if (viewfinderFrame != null) {
                    viewfinderFrame.setBackgroundResource(R.drawable.scanner_viewfinder_frame);
                }
                if (textScannerHint != null) {
                    textScannerHint.setText(R.string.scan_hint_default);
                }
            }
        }, 1200);
    }

    private void initSuccessAudioTrack() {
        try {
            // 860 Hz square wave for 60ms
            int sampleRate = 44100;
            int durationMs = 60;
            double frequencyHz = 860.0;
            int numSamples = (int) (sampleRate * (durationMs / 1000.0));
            short[] buffer = new short[numSamples];

            // 2ms linear ramp to prevent start/end speaker pop
            int fadeSamples = (int) (sampleRate * 0.002);
            double periodSamples = (double) sampleRate / frequencyHz;
            short amplitude = (short) (Short.MAX_VALUE * 0.75);

            for (int i = 0; i < numSamples; i++) {
                // Square wave: positive for first half of period, negative for second half
                double posInPeriod = (i % periodSamples) / periodSamples;
                double val = posInPeriod < 0.5 ? 1.0 : -1.0;

                if (i < fadeSamples) {
                    val *= ((double) i / fadeSamples);
                } else if (i > numSamples - fadeSamples) {
                    val *= ((double) (numSamples - i) / fadeSamples);
                }

                buffer[i] = (short) (val * amplitude);
            }

            AudioAttributes attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build();

            AudioFormat format = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();

            successAudioTrack = new AudioTrack(
                    attributes,
                    format,
                    buffer.length * 2,
                    AudioTrack.MODE_STATIC,
                    AudioManager.AUDIO_SESSION_ID_GENERATE
            );

            successAudioTrack.write(buffer, 0, buffer.length);
        } catch (Exception e) {
            Log.w(TAG, "Failed to initialize success AudioTrack", e);
            successAudioTrack = null;
        }
    }

    private void playSuccessFeedbackTone() {
        try {
            if (successAudioTrack != null) {
                successAudioTrack.stop();
                successAudioTrack.reloadStaticData();
                successAudioTrack.play();
            } else if (toneGenerator != null) {
                toneGenerator.startTone(ToneGenerator.TONE_PROP_BEEP, 60);
            } else {
                Uri alertUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                if (alertUri != null) {
                    Ringtone ringtone = RingtoneManager.getRingtone(getApplicationContext(), alertUri);
                    if (ringtone != null) {
                        ringtone.play();
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to play success feedback tone", e);
        }
    }

    private void playInvalidFeedbackTone() {
        try {
            if (toneGenerator != null) {
                // Hardware scanner error tone: distinct double-tone error beep
                toneGenerator.startTone(ToneGenerator.TONE_PROP_NACK, 250);
            } else {
                Uri alertUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);
                if (alertUri != null) {
                    Ringtone ringtone = RingtoneManager.getRingtone(getApplicationContext(), alertUri);
                    if (ringtone != null) {
                        ringtone.play();
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Failed to play invalid feedback tone", e);
        }
    }

    @SuppressWarnings("deprecation")
    private void vibrateSuccessFeedback() {
        try {
            Vibrator vibrator = getVibrator();
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE));
                } else {
                    vibrator.vibrate(100);
                }
            }
        } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void vibrateInvalidFeedback() {
        try {
            Vibrator vibrator = getVibrator();
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    long[] timings = {0, 60, 80, 60};
                    vibrator.vibrate(VibrationEffect.createWaveform(timings, -1));
                } else {
                    vibrator.vibrate(100);
                }
            }
        } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    private Vibrator getVibrator() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            VibratorManager vibratorManager = (VibratorManager) getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            return vibratorManager != null ? vibratorManager.getDefaultVibrator() : null;
        } else {
            return (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        mainHandler.removeCallbacksAndMessages(null);
        if (cameraExecutor != null) {
            cameraExecutor.shutdown();
        }
        if (toneGenerator != null) {
            try {
                toneGenerator.release();
            } catch (Exception ignored) {}
        }
        if (successAudioTrack != null) {
            try {
                successAudioTrack.release();
            } catch (Exception ignored) {}
        }
    }
}
