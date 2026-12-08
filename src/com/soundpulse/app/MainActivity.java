package com.soundpulse.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.provider.Settings;
import android.util.Base64;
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
import org.json.JSONArray;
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

    private final BroadcastReceiver appsReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            notifyAppsChanged();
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
        registerReceiver(
            appsReceiver,
            new IntentFilter(AudioEngineService.ACTION_APPS_CHANGED),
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

    private final java.util.HashMap<String, String> iconCache = new java.util.HashMap<>();
    private final java.util.HashMap<String, String> labelCache = new java.util.HashMap<>();

    private String labelFor(String pkg) {
        synchronized (labelCache) {
            String c = labelCache.get(pkg);
            if (c != null) return c;
        }
        String label = pkg;
        try {
            PackageManager pm = getPackageManager();
            label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
            synchronized (labelCache) { labelCache.put(pkg, label); }
        } catch (Throwable ignored) {}
        return label;
    }

    private boolean isInstalled(String pkg) {
        try {
            getPackageManager().getApplicationInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Ask the engine to re-read profiles / app rules and re-apply (smoothly ramped). */
    private void pokeEngine() {
        try {
            Intent svc = new Intent(this, AudioEngineService.class);
            svc.setAction(AudioEngineService.ACTION_APPLY);
            startForegroundService(svc);
        } catch (Throwable ignored) {}
    }

    private void notifyAppsChanged() {
        if (!pageLoaded || webView == null) return;
        webView.post(() -> webView.evaluateJavascript(
            "if (window.onAppsChanged) window.onAppsChanged();", null
        ));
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

    @Override
    protected void onResume() {
        super.onResume();
        pushMediaVolumeToWeb();
        // Returning from the Notification access screen: refresh the Apps tab and let
        // the engine start using media sessions right away.
        if (pageLoaded) {
            if (AudioEngineService.isRunning) pokeEngine(); // never restart it if turned off
            notifyAppsChanged();
        }
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(deviceReceiver); } catch (Throwable ignored) {}
        try { unregisterReceiver(appsReceiver); } catch (Throwable ignored) {}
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

        // ===== Apps section =====

        @JavascriptInterface
        public String getAppsState() {
            try {
                AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(MainActivity.this);
                JSONObject out = new JSONObject();
                out.put("isHeadphone", snap.isHeadphone);
                out.put("deviceKey", snap.key);
                JSONObject prof = snap.isHeadphone
                    ? AudioEngineService.loadProfile(MainActivity.this, snap.key)
                    : new JSONObject();
                String name = prof.optString("deviceName", snap.name);
                out.put("deviceName", name.isEmpty() ? snap.name : name);
                out.put("headphone", prof);
                out.put("notifAccess", AudioEngineService.hasNotificationAccess(MainActivity.this));

                String np = snap.isHeadphone ? AudioEngineService.nowPlayingPkg : null;
                out.put("nowPlaying", np != null ? np : JSONObject.NULL);

                JSONArray apps = new JSONArray();
                if (snap.isHeadphone) {
                    JSONObject rules = AudioEngineService.loadAppRules(MainActivity.this, snap.key);
                    java.util.Iterator<String> it = rules.keys();
                    while (it.hasNext()) {
                        String pkg = it.next();
                        JSONObject r = rules.optJSONObject(pkg);
                        if (r == null) continue;
                        JSONObject a = new JSONObject(r.toString());
                        a.put("pkg", pkg);
                        a.put("label", labelFor(pkg));
                        a.put("installed", isInstalled(pkg));
                        apps.put(a);
                    }
                }
                out.put("apps", apps);
                if (np != null) out.put("nowPlayingLabel", labelFor(np));
                return out.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        @JavascriptInterface
        public String getInstalledApps() {
            JSONArray arr = new JSONArray();
            try {
                PackageManager pm = getPackageManager();
                Intent q = new Intent(Intent.ACTION_MAIN);
                q.addCategory(Intent.CATEGORY_LAUNCHER);
                java.util.List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
                java.util.TreeMap<String, String> sorted = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
                java.util.HashSet<String> seen = new java.util.HashSet<>();
                for (ResolveInfo ri : list) {
                    String pkg = ri.activityInfo.packageName;
                    if (pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                    String label = ri.loadLabel(pm).toString();
                    sorted.put(label + "\u0000" + pkg, pkg);
                }
                for (java.util.Map.Entry<String, String> e : sorted.entrySet()) {
                    JSONObject o = new JSONObject();
                    o.put("pkg", e.getValue());
                    o.put("label", e.getKey().substring(0, e.getKey().indexOf('\u0000')));
                    arr.put(o);
                }
            } catch (Exception ignored) {}
            return arr.toString();
        }

        @JavascriptInterface
        public String getAppIcon(String pkg) {
            synchronized (iconCache) {
                String cached = iconCache.get(pkg);
                if (cached != null) return cached;
            }
            String url = "";
            try {
                Drawable d = getPackageManager().getApplicationIcon(pkg);
                int size = 96;
                Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(bmp);
                d.setBounds(0, 0, size, size);
                d.draw(c);
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
                bmp.compress(Bitmap.CompressFormat.PNG, 100, bos);
                url = "data:image/png;base64," + Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP);
            } catch (Throwable ignored) {}
            synchronized (iconCache) { iconCache.put(pkg, url); }
            return url;
        }

        /** Creates or updates one app rule for the connected headphone and re-applies audio. */
        @JavascriptInterface
        public void saveAppRule(String pkg, String ruleJson) {
            try {
                AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(MainActivity.this);
                if (!snap.isHeadphone || pkg == null || pkg.isEmpty()) return;
                JSONObject rules = AudioEngineService.loadAppRules(MainActivity.this, snap.key);
                JSONObject in = new JSONObject(ruleJson);
                JSONObject r = rules.optJSONObject(pkg);
                if (r == null) {
                    r = new JSONObject();
                    r.put("addedAt", System.currentTimeMillis());
                }
                r.put("enabled", in.optBoolean("enabled", true));
                r.put("mode", "custom".equals(in.optString("mode")) ? "custom" : "follow");
                double bal = Math.max(-10.0, Math.min(10.0, Math.round(in.optDouble("balanceDb", 0.0) * 10.0) / 10.0));
                r.put("balanceDb", bal);
                r.put("boostDb", Math.max(0.0, Math.min(15.0, in.optDouble("boostDb", 0.0))));
                r.put("isNew", in.optBoolean("isNew", false));
                if (in.has("addedAt")) r.put("addedAt", in.optLong("addedAt"));
                if (in.has("lastSeen")) r.put("lastSeen", in.optLong("lastSeen"));
                rules.put(pkg, r);
                AudioEngineService.saveAppRules(MainActivity.this, snap.key, rules);
                pokeEngine();
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void removeAppRule(String pkg) {
            AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(MainActivity.this);
            if (!snap.isHeadphone) return;
            JSONObject rules = AudioEngineService.loadAppRules(MainActivity.this, snap.key);
            rules.remove(pkg);
            AudioEngineService.saveAppRules(MainActivity.this, snap.key, rules);
            pokeEngine();
        }

        @JavascriptInterface
        public void openNotificationAccess() {
            runOnUiThread(() -> {
                ComponentName comp = new ComponentName(MainActivity.this, MediaListenerService.class);
                try {
                    Intent i;
                    if (Build.VERSION.SDK_INT >= 30) {
                        i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
                        i.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, comp.flattenToString());
                    } else {
                        i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
                    }
                    startActivity(i);
                } catch (Throwable t) {
                    try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); } catch (Throwable ignored) {}
                }
            });
        }

        @JavascriptInterface
        public void openAppInfo() {
            runOnUiThread(() -> {
                try {
                    Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                    i.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(i);
                } catch (Throwable ignored) {}
            });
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
