package com.soundpulse.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.view.Window;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView webView;
    private boolean pageLoaded = false;
    private volatile boolean calibTonePlaying = false;
    private volatile String calibToneMode = "voice";
    private Thread calibThread = null;

    private final BroadcastReceiver deviceReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (pageLoaded && webView != null) {
                webView.post(() -> webView.evaluateJavascript(
                    "if (window.onAudioDeviceChanged) window.onAudioDeviceChanged();", null
                ));
            }
        }
    };

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (Build.VERSION.SDK_INT >= 33) {
            boolean needNotif = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED;
            boolean needBt = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED;
            if (needNotif || needBt) {
                requestPermissions(new String[]{
                    Manifest.permission.POST_NOTIFICATIONS,
                    Manifest.permission.BLUETOOTH_CONNECT
                }, 101);
            }
        } else if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, 101);
            }
        }

        boolean systemDark = isSystemDarkMode();
        webView = new WebView(this);
        webView.setBackgroundColor(Color.parseColor(systemDark ? "#0E0E14" : "#FAF7FF"));
        setContentView(webView);

        enableEdgeToEdge();
        applySystemBarTheme(systemDark);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);

        webView.addJavascriptInterface(new SoundBridge(), "SoundBridge");
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                pageLoaded = true;
                injectDynamicColors();
                injectSystemTheme(isSystemDarkMode());
                startForegroundService(new Intent(MainActivity.this, AudioEngineService.class));
                webView.post(() -> webView.evaluateJavascript(
                    "if (window.onAudioDeviceChanged) window.onAudioDeviceChanged();", null
                ));
            }
        });

        registerReceiver(
            deviceReceiver,
            new IntentFilter(AudioEngineService.ACTION_DEVICE_CHANGED),
            Context.RECEIVER_NOT_EXPORTED
        );

        webView.loadUrl("file:///android_asset/www/index.html");
    }

    @Override
    protected void onDestroy() {
        stopCalibToneInternal();
        try { unregisterReceiver(deviceReceiver); } catch (Throwable ignored) {}
        super.onDestroy();
    }

    private void stopCalibToneInternal() {
        calibTonePlaying = false;
        if (calibThread != null) {
            try { calibThread.join(250); } catch (InterruptedException ignored) {}
            calibThread = null;
        }
    }

    private boolean isSystemDarkMode() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
    }

    private void injectSystemTheme(boolean isDark) {
        if (webView == null) return;
        webView.post(() -> webView.evaluateJavascript(
            "if (window.setSystemTheme) window.setSystemTheme(" + isDark + ");", null
        ));
    }

    private String colorHex(int resId) {
        return String.format("#%06X", (0xFFFFFF & getColor(resId)));
    }

    private void injectDynamicColors() {
        if (Build.VERSION.SDK_INT < 31) return;
        try {
            JSONObject p = new JSONObject();
            p.put("darkPrimary", colorHex(android.R.color.system_accent1_200));
            p.put("darkOnPrimary", colorHex(android.R.color.system_accent1_800));
            p.put("darkPrimaryContainer", colorHex(android.R.color.system_accent1_700));
            p.put("darkOnPrimaryContainer", colorHex(android.R.color.system_accent1_100));
            p.put("lightPrimary", colorHex(android.R.color.system_accent1_600));
            p.put("lightOnPrimary", colorHex(android.R.color.system_accent1_0));
            p.put("lightPrimaryContainer", colorHex(android.R.color.system_accent1_100));
            p.put("lightOnPrimaryContainer", colorHex(android.R.color.system_accent1_900));
            final String js = "if (window.applyDynamicColors) window.applyDynamicColors(" + p.toString() + ");";
            webView.post(() -> webView.evaluateJavascript(js, null));
        } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void enableEdgeToEdge() {
        try {
            Window w = getWindow();
            w.setStatusBarColor(Color.TRANSPARENT);
            w.setNavigationBarColor(Color.TRANSPARENT);
            if (Build.VERSION.SDK_INT >= 29) {
                w.setNavigationBarContrastEnforced(false);
                w.setStatusBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= 30) {
                w.setDecorFitsSystemWindows(false);
            }
        } catch (Throwable ignored) {}
    }

    @SuppressWarnings("deprecation")
    private void applySystemBarTheme(boolean isDark) {
        try {
            Window w = getWindow();
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = w.getInsetsController();
                if (c != null) {
                    c.setSystemBarsAppearance(
                        isDark ? 0 : WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    );
                    c.setSystemBarsAppearance(0, WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS);
                }
            }
        } catch (Throwable ignored) {}
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean isDark = (newConfig.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        if (pageLoaded) {
            injectSystemTheme(isDark);
            injectDynamicColors();
            applySystemBarTheme(isDark);
        }
    }

    public class SoundBridge {
        @JavascriptInterface
        public boolean isSystemDark() {
            return isSystemDarkMode();
        }

        @JavascriptInterface
        public void setTheme(boolean isDark, boolean isAmoled) {
            runOnUiThread(() -> {
                applySystemBarTheme(isDark);
                if (webView != null) {
                    String bg = isAmoled ? "#000000" : (isDark ? "#0E0E14" : "#FAF7FF");
                    webView.setBackgroundColor(Color.parseColor(bg));
                }
            });
        }

        @JavascriptInterface
        public String getActiveDeviceAndProfile() {
            try {
                AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(MainActivity.this);
                JSONObject prof = snap.isHeadphone
                    ? AudioEngineService.loadProfile(MainActivity.this, snap.key)
                    : new JSONObject();
                String displayName = snap.isHeadphone
                    ? prof.optString("deviceName", snap.name)
                    : snap.name;
                if (displayName.isEmpty()) displayName = snap.name;

                JSONObject obj = new JSONObject();
                obj.put("deviceKey", snap.key);
                obj.put("deviceName", displayName);
                obj.put("isHeadphone", snap.isHeadphone);
                obj.put("running", AudioEngineService.isRunning);
                obj.put("dpAttached", AudioEngineService.dpAttached);
                obj.put("leAttached", AudioEngineService.leAttached);
                obj.put("error", AudioEngineService.lastError);
                obj.put("profile", prof);
                return obj.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void applyDeviceSettings(String deviceKey, String deviceName, boolean enabled, float leftDb, float rightDb, float boostDb, float leftClarityDb, float rightClarityDb, boolean limiterOn, String preset) {
            if (deviceKey == null || "speaker".equals(deviceKey)) return;
            Intent svc = new Intent(MainActivity.this, AudioEngineService.class);
            svc.setAction(AudioEngineService.ACTION_APPLY);
            svc.putExtra("fromUi", true);
            svc.putExtra("deviceKey", deviceKey);
            svc.putExtra("deviceName", deviceName);
            svc.putExtra("enabled", enabled);
            svc.putExtra("leftDb", leftDb);
            svc.putExtra("rightDb", rightDb);
            svc.putExtra("boostDb", boostDb);
            svc.putExtra("leftClarityDb", leftClarityDb);
            svc.putExtra("rightClarityDb", rightClarityDb);
            svc.putExtra("limiter", limiterOn);
            svc.putExtra("preset", preset);
            startForegroundService(svc);
        }

        @JavascriptInterface
        public String getAllProfiles() {
            return AudioEngineService.getAllProfilesJson(MainActivity.this);
        }

        @JavascriptInterface
        public void renameProfile(String key, String newName) {
            AudioEngineService.renameProfile(MainActivity.this, key, newName);
            startForegroundService(new Intent(MainActivity.this, AudioEngineService.class));
        }

        @JavascriptInterface
        public void deleteProfile(String key) {
            AudioEngineService.deleteProfile(MainActivity.this, key);
            startForegroundService(new Intent(MainActivity.this, AudioEngineService.class));
        }

        @JavascriptInterface
        public boolean getAutoApply() {
            SharedPreferences sp = getSharedPreferences(AudioEngineService.PREFS_NAME, MODE_PRIVATE);
            return sp.getBoolean("auto_apply_enabled", true);
        }

        @JavascriptInterface
        public void setAutoApply(boolean enabled) {
            getSharedPreferences(AudioEngineService.PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putBoolean("auto_apply_enabled", enabled)
                .apply();
        }

        @JavascriptInterface
        public int getAppVersionCode() {
            try {
                return (int) getPackageManager().getPackageInfo(getPackageName(), 0).getLongVersionCode();
            } catch (Exception e) {
                return 3;
            }
        }

        @JavascriptInterface
        public void downloadAndInstallUpdate(final String apkUrl) {
            new Thread(() -> {
                try {
                    java.net.URL u = new java.net.URL(apkUrl);
                    java.net.HttpURLConnection conn = (java.net.HttpURLConnection) u.openConnection();
                    conn.setInstanceFollowRedirects(true);
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(25000);
                    int total = conn.getContentLength();
                    java.io.File outFile = new java.io.File(getCacheDir(), "SoundPulse-update.apk");
                    try (java.io.InputStream is = conn.getInputStream();
                         java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile)) {
                        byte[] buf = new byte[8192];
                        int read;
                        long downloaded = 0;
                        int lastPct = -1;
                        while ((read = is.read(buf)) != -1) {
                            fos.write(buf, 0, read);
                            downloaded += read;
                            if (total > 0) {
                                int pct = (int) ((downloaded * 100) / total);
                                if (pct != lastPct && (pct % 10 == 0 || pct == 100)) {
                                    lastPct = pct;
                                    final int p = pct;
                                    webView.post(() -> webView.evaluateJavascript(
                                        "if (window.__onUpdateProgress) window.__onUpdateProgress(" + p + ");", null
                                    ));
                                }
                            }
                        }
                    }
                    runOnUiThread(() -> {
                        android.net.Uri apkUri = android.net.Uri.parse("content://com.soundpulse.app.apkprovider/update.apk");
                        Intent install = new Intent(Intent.ACTION_VIEW);
                        install.setDataAndType(apkUri, "application/vnd.android.package-archive");
                        install.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(install);
                        webView.evaluateJavascript("if (window.__onUpdateReady) window.__onUpdateReady();", null);
                    });
                } catch (Exception e) {
                    webView.post(() -> webView.evaluateJavascript(
                        "if (window.__onUpdateError) window.__onUpdateError();", null
                    ));
                }
            }).start();
        }

        @JavascriptInterface
        public void startCalibrationTone(final String mode) {
            calibToneMode = mode != null ? mode : "voice";
            if (calibTonePlaying) return;
            calibTonePlaying = true;
            calibThread = new Thread(() -> {
                AudioTrack track = null;
                try {
                    int sampleRate = 44100;
                    int minBuf = AudioTrack.getMinBufferSize(
                        sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
                    );
                    track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                        .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build())
                        .setBufferSizeInBytes(Math.max(minBuf, 8192))
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .build();
                    track.play();
                    Intent reg = new Intent(MainActivity.this, AudioEngineService.class);
                    reg.setAction(AudioEngineService.ACTION_REGISTER_SESSION);
                    reg.putExtra("sessionId", track.getAudioSessionId());
                    startForegroundService(reg);

                    int chunkFrames = 2048;
                    short[] buf = new short[chunkFrames * 2];
                    long sampleIdx = 0;
                    while (calibTonePlaying) {
                        boolean isClarity = "clarity".equals(calibToneMode);
                        for (int i = 0; i < chunkFrames; i++) {
                            double t = (double) sampleIdx / sampleRate;
                            double sig;
                            if (isClarity) {
                                // Gentle 2.8 kHz speech clarity tone
                                sig = Math.sin(2.0 * Math.PI * 2800.0 * t) * 7500.0;
                            } else {
                                // Warm voice-band dual tone (330 Hz + 660 Hz)
                                sig = (Math.sin(2.0 * Math.PI * 330.0 * t) * 0.65
                                    + Math.sin(2.0 * Math.PI * 660.0 * t) * 0.35) * 9500.0;
                            }
                            short s = (short) sig;
                            buf[i * 2] = s;
                            buf[i * 2 + 1] = s;
                            sampleIdx++;
                        }
                        track.write(buf, 0, buf.length);
                    }
                } catch (Throwable ignored) {
                } finally {
                    if (track != null) {
                        try { track.stop(); track.release(); } catch (Throwable ignored) {}
                    }
                }
            });
            calibThread.start();
        }

        @JavascriptInterface
        public void stopCalibrationTone() {
            stopCalibToneInternal();
        }

        @JavascriptInterface
        public int getMediaVolumePercent() {
            AudioManager am = getSystemService(AudioManager.class);
            if (am == null) return 50;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            return max > 0 ? Math.round((cur * 100f) / max) : 50;
        }

        @JavascriptInterface
        public void setMediaVolumePercent(int pct) {
            AudioManager am = getSystemService(AudioManager.class);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int target = Math.max(0, Math.min(max, Math.round((pct / 100f) * max)));
            am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
        }

        @JavascriptInterface
        public void playTestTone(final String channel) {
            new Thread(() -> {
                try {
                    int sampleRate = 44100;
                    double durationSec = 0.7;
                    int numFrames = (int) (sampleRate * durationSec);
                    short[] samples = new short[numFrames * 2];
                    double freq = "right".equals(channel) ? 523.25 : 440.0;
                    boolean playLeft = "left".equals(channel) || "stereo".equals(channel);
                    boolean playRight = "right".equals(channel) || "stereo".equals(channel);

                    for (int i = 0; i < numFrames; i++) {
                        double env = Math.min(1.0, i / 1200.0) * Math.min(1.0, (numFrames - i) / 1500.0);
                        short val = (short) (Math.sin(2.0 * Math.PI * freq * i / sampleRate) * 14000 * env);
                        samples[i * 2] = playLeft ? val : 0;
                        samples[i * 2 + 1] = playRight ? val : 0;
                    }

                    AudioTrack track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build())
                        .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build())
                        .setBufferSizeInBytes(samples.length * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build();

                    track.write(samples, 0, samples.length);
                    Intent reg = new Intent(MainActivity.this, AudioEngineService.class);
                    reg.setAction(AudioEngineService.ACTION_REGISTER_SESSION);
                    reg.putExtra("sessionId", track.getAudioSessionId());
                    startForegroundService(reg);
                    track.play();
                    Thread.sleep(780);
                    track.stop();
                    track.release();
                } catch (Throwable ignored) {}
            }).start();
        }
    }
}
