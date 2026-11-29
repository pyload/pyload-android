package org.pyload.android.client;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.Image;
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
import androidx.annotation.OptIn;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.Camera;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;
import androidx.core.content.ContextCompat;

import com.google.common.util.concurrent.ListenableFuture;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;

import org.pyload.android.client.models.Server;
import org.pyload.android.client.module.LanguageUtils;
import org.pyload.android.client.module.Utils;

import java.util.List;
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
    private BarcodeScanner barcodeScanner;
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

        BarcodeScannerOptions options = new BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build();
        barcodeScanner = BarcodeScanning.getClient(options);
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

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void processImageProxy(ImageProxy imageProxy) {
        if (isScanned) {
            imageProxy.close();
            return;
        }

        Image mediaImage = imageProxy.getImage();
        if (mediaImage != null) {
            InputImage image = InputImage.fromMediaImage(mediaImage, imageProxy.getImageInfo().getRotationDegrees());
            barcodeScanner.process(image)
                    .addOnSuccessListener(this::handleBarcodes)
                    .addOnFailureListener(e -> Log.e(TAG, "Barcode processing failed", e))
                    .addOnCompleteListener(task -> imageProxy.close());
        } else {
            imageProxy.close();
        }
    }

    private synchronized void handleBarcodes(List<Barcode> barcodes) {
        if (isScanned || barcodes == null || barcodes.isEmpty()) return;

        boolean foundValid = false;
        boolean foundAnyQr = false;

        for (Barcode barcode : barcodes) {
            String rawValue = barcode.getRawValue();
            if (rawValue != null && !rawValue.trim().isEmpty()) {
                foundAnyQr = true;
                Server server = Utils.parsePyloadServerQr(rawValue.trim());
                if (server != null) {
                    isScanned = true;
                    foundValid = true;
                    playSuccessFeedbackTone();
                    vibrateSuccessFeedback();

                    Intent resultIntent = new Intent();
                    resultIntent.putExtra(EXTRA_SCANNED_DATA, rawValue.trim());
                    setResult(RESULT_OK, resultIntent);
                    mainHandler.postDelayed(this::finish, 150);
                    break;
                }
            }
        }

        if (!foundValid && foundAnyQr) {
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
        if (barcodeScanner != null) {
            barcodeScanner.close();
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
