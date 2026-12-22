package com.soundpulse.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.Window;
import android.view.WindowInsetsController;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import org.json.JSONObject;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

public class MainActivity extends Activity {
    private WebView webView;
    private boolean pageLoaded = false;
    private BroadcastReceiver volumeReceiver;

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
        webView.setHapticFeedbackEnabled(true);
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
                AudioEngineService.startRequestedAt = System.currentTimeMillis();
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

        volumeReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                pushMediaVolumeToWeb();
            }
        };
        IntentFilter volFilter = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(volumeReceiver, volFilter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(volumeReceiver, volFilter);
        }

        webView.loadUrl("file:///android_asset/www/index.html");
    }

    private void pushMediaVolumeToWeb() {
        if (!pageLoaded || webView == null) return;
        AudioManager am = getSystemService(AudioManager.class);
        if (am == null) return;
        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        final int pct = max > 0 ? Math.round((cur * 100f) / max) : 50;
        webView.post(() -> webView.evaluateJavascript(
            "if (window.onMediaVolumeChanged) window.onMediaVolumeChanged(" + pct + ");", null
        ));
    }

    /** Back closes an open sheet first; only then does it leave the app. */
    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (webView == null || !pageLoaded) {
            super.onBackPressed();
            return;
        }
        webView.evaluateJavascript("(function(){ return window.handleAndroidBack ? window.handleAndroidBack() : false; })()", value -> {
            if (!"true".equals(value)) MainActivity.super.onBackPressed();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        pushMediaVolumeToWeb();
        // Opening the app repairs the engine if it got stuck (no more force stop needed).
        AudioEngineService.repairIfRunning();
        // Pick up changes made from the Quick Settings tile or the notification while we were away.
        if (pageLoaded && webView != null) {
            webView.evaluateJavascript("if (window.onAudioDeviceChanged) window.onAudioDeviceChanged();", null);
        }
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(deviceReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(volumeReceiver); } catch (Throwable ignored) {}
        super.onDestroy();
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
                obj.put("profile", prof);
                obj.put("engineOn", AudioEngineService.isEngineOn());
                return obj.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public void applyDeviceSettings(String deviceKey, String deviceName, boolean enabled, float balanceDb, float boostDb, boolean limiterOn, String preset) {
            if (deviceKey == null || "speaker".equals(deviceKey)) return;
            Intent svc = new Intent(MainActivity.this, AudioEngineService.class);
            svc.setAction(AudioEngineService.ACTION_APPLY);
            svc.putExtra("fromUi", true);
            svc.putExtra("deviceKey", deviceKey);
            svc.putExtra("deviceName", deviceName);
            svc.putExtra("enabled", enabled);
            svc.putExtra("balanceDb", balanceDb);
            svc.putExtra("boostDb", boostDb);
            svc.putExtra("limiter", limiterOn);
            svc.putExtra("preset", preset);
            AudioEngineService.startRequestedAt = System.currentTimeMillis();
            startForegroundService(svc);
        }

        @JavascriptInterface
        public String getAllProfiles() {
            return AudioEngineService.getAllProfilesJson(MainActivity.this);
        }

        @JavascriptInterface
        public void renameProfile(String key, String newName) {
            AudioEngineService.renameProfile(MainActivity.this, key, newName);
            AudioEngineService.startRequestedAt = System.currentTimeMillis();
                startForegroundService(new Intent(MainActivity.this, AudioEngineService.class));
        }

        @JavascriptInterface
        public void deleteProfile(String key) {
            AudioEngineService.deleteProfile(MainActivity.this, key);
            AudioEngineService.startRequestedAt = System.currentTimeMillis();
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
                    URL u = new URL(apkUrl);
                    HttpURLConnection conn = (HttpURLConnection) u.openConnection();
                    conn.setInstanceFollowRedirects(true);
                    conn.setConnectTimeout(12000);
                    conn.setReadTimeout(25000);
                    int total = conn.getContentLength();
                    File outFile = new File(getCacheDir(), "SoundPulse-update.apk");
                    try (InputStream is = conn.getInputStream();
                         FileOutputStream fos = new FileOutputStream(outFile)) {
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
                        Uri apkUri = Uri.parse("content://com.soundpulse.app.apkprovider/update.apk");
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
        public void haptic(final String type) {
            if (webView == null) return;
            runOnUiThread(() -> {
                try {
                    Vibrator vib = null;
                    if (Build.VERSION.SDK_INT >= 31) {
                        VibratorManager vm = getSystemService(VibratorManager.class);
                        if (vm != null) vib = vm.getDefaultVibrator();
                    } else {
                        vib = getSystemService(Vibrator.class);
                    }
                    if (vib != null && vib.hasVibrator()) {
                        boolean isStrong = "confirm".equals(type) || "toggle_on".equals(type);
                        int ms = isStrong ? 12 : 8;
                        int amp = vib.hasAmplitudeControl() ? (isStrong ? 55 : 38) : VibrationEffect.DEFAULT_AMPLITUDE;
                        vib.vibrate(VibrationEffect.createOneShot(ms, amp));
                        return;
                    }
                } catch (Throwable ignored) {}
                webView.performHapticFeedback(
                    HapticFeedbackConstants.KEYBOARD_TAP,
                    HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
                );
            });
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
    }
}
