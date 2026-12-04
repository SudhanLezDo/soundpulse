package com.soundpulse.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.LoudnessEnhancer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

public class AudioEngineService extends Service {
    public static final String CHANNEL_ID = "soundpulse_engine";
    public static final String ACTION_APPLY = "com.soundpulse.app.APPLY";
    public static final String ACTION_STOP = "com.soundpulse.app.STOP";
    public static final String ACTION_DEVICE_CHANGED = "com.soundpulse.app.DEVICE_CHANGED";
    public static final String PREFS_NAME = "soundpulse_profiles";

    public static volatile boolean isRunning = false;
    public static volatile boolean dpAttached = false;
    public static volatile boolean leAttached = false;
    public static volatile boolean isHeadphoneConnected = false;
    public static volatile String currentDeviceKey = "speaker";
    public static volatile String currentDeviceName = "Phone Speaker";
    public static volatile String lastError = "";

    private static class SessionEffects {
        DynamicsProcessing dp;
        LoudnessEnhancer le;
        boolean dpHasLimiter = false;
    }

    private final Map<Integer, SessionEffects> sessionMap = new HashMap<>();
    private AudioManager audioManager;
    private AudioDeviceCallback deviceCallback;
    private BroadcastReceiver sessionReceiver;

    public static class DeviceInfoSnapshot {
        public final String key;
        public final String name;
        public final boolean isHeadphone;

        public DeviceInfoSnapshot(String key, String name, boolean isHeadphone) {
            this.key = key;
            this.name = name;
            this.isHeadphone = isHeadphone;
        }
    }

    public static DeviceInfoSnapshot detectActiveOutput(Context ctx) {
        AudioManager am = ctx.getSystemService(AudioManager.class);
        if (am == null) return new DeviceInfoSnapshot("speaker", "Phone Speaker", false);
        AudioDeviceInfo[] outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);

        AudioDeviceInfo bt = null;
        AudioDeviceInfo usb = null;
        AudioDeviceInfo wired = null;

        for (AudioDeviceInfo d : outputs) {
            if (!d.isSink()) continue;
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || t == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                bt = d;
            } else if (t == AudioDeviceInfo.TYPE_USB_HEADSET || t == AudioDeviceInfo.TYPE_USB_DEVICE) {
                if (usb == null) usb = d;
            } else if (t == AudioDeviceInfo.TYPE_WIRED_HEADSET || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES) {
                if (wired == null) wired = d;
            }
        }

        if (bt != null) {
            String prod = "Bluetooth Headphones";
            try {
                CharSequence pn = bt.getProductName();
                if (pn != null && !pn.toString().trim().isEmpty()) prod = pn.toString().trim();
            } catch (Throwable ignored) {}
            String addr = "";
            try {
                if (bt.getAddress() != null) addr = bt.getAddress().trim();
            } catch (Throwable ignored) {}
            return new DeviceInfoSnapshot("bt:" + prod + ":" + addr, prod, true);
        }
        if (usb != null) {
            String prod = "USB Headphones";
            try {
                CharSequence pn = usb.getProductName();
                if (pn != null && !pn.toString().trim().isEmpty()) prod = pn.toString().trim();
            } catch (Throwable ignored) {}
            return new DeviceInfoSnapshot("usb:" + prod, prod, true);
        }
        if (wired != null) {
            return new DeviceInfoSnapshot("wired:headset", "Wired Headphones", true);
        }
        return new DeviceInfoSnapshot("speaker", "Phone Speaker", false);
    }

    public static JSONObject loadProfile(Context ctx, String deviceKey) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String raw = sp.getString("prof_" + deviceKey, null);
        JSONObject obj = new JSONObject();
        try {
            if (raw != null) obj = new JSONObject(raw);
            if (!obj.has("enabled")) obj.put("enabled", true);
            if (!obj.has("balanceDb")) {
                double legacyDiff = obj.optDouble("rightDb", 0.0) - obj.optDouble("leftDb", 0.0);
                double clamped = Math.max(-10.0, Math.min(10.0, Math.round(legacyDiff * 10.0) / 10.0));
                obj.put("balanceDb", clamped);
            }
            if (!obj.has("boostDb")) obj.put("boostDb", 0.0);
            if (!obj.has("limiter")) obj.put("limiter", true);
            if (!obj.has("preset")) obj.put("preset", "balanced");
        } catch (Exception ignored) {}
        return obj;
    }

    public static void saveProfile(Context ctx, String deviceKey, String deviceName, boolean enabled, float balanceDb, float boostDb, boolean limiter, String preset) {
        if (deviceKey == null || "speaker".equals(deviceKey)) return;
        try {
            JSONObject existing = loadProfile(ctx, deviceKey);
            String finalName = (existing.has("deviceName") && !existing.optString("deviceName").isEmpty())
                ? existing.optString("deviceName")
                : (deviceName != null ? deviceName : deviceKey);

            float clampedBal = Math.max(-10.0f, Math.min(10.0f, Math.round(balanceDb * 10f) / 10f));
            JSONObject obj = new JSONObject();
            obj.put("deviceKey", deviceKey);
            obj.put("deviceName", finalName);
            obj.put("enabled", enabled);
            obj.put("balanceDb", clampedBal);
            obj.put("boostDb", boostDb);
            obj.put("limiter", limiter);
            obj.put("preset", preset != null ? preset : "");
            obj.put("updatedAt", System.currentTimeMillis());
            ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .edit()
                .putString("prof_" + deviceKey, obj.toString())
                .apply();
        } catch (Exception ignored) {}
    }

    public static String getAllProfilesJson(Context ctx) {
        JSONArray arr = new JSONArray();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            for (Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
                if (entry.getKey().startsWith("prof_") && entry.getValue() instanceof String) {
                    JSONObject obj = new JSONObject((String) entry.getValue());
                    if (!obj.has("deviceKey")) obj.put("deviceKey", entry.getKey().substring(5));
                    arr.put(obj);
                }
            }
        } catch (Exception ignored) {}
        return arr.toString();
    }

    public static void renameProfile(Context ctx, String deviceKey, String newName) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
            String raw = sp.getString("prof_" + deviceKey, null);
            if (raw == null) return;
            JSONObject obj = new JSONObject(raw);
            obj.put("deviceName", newName.trim());
            sp.edit().putString("prof_" + deviceKey, obj.toString()).apply();
        } catch (Exception ignored) {}
    }

    public static void deleteProfile(Context ctx, String deviceKey) {
        ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .remove("prof_" + deviceKey)
            .apply();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        sessionMap.put(0, new SessionEffects());

        audioManager = getSystemService(AudioManager.class);
        if (audioManager != null) {
            deviceCallback = new AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                    syncActiveDeviceAndApply();
                }

                @Override
                public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                    syncActiveDeviceAndApply();
                }
            };
            audioManager.registerAudioDeviceCallback(deviceCallback, new Handler(Looper.getMainLooper()));
        }

        sessionReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String action = intent.getAction();
                int sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0);
                if (sessionId <= 0) return;

                if (AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                    if (!sessionMap.containsKey(sessionId)) {
                        sessionMap.put(sessionId, new SessionEffects());
                    }
                    syncActiveDeviceAndApply();
                } else if (AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                    SessionEffects se = sessionMap.remove(sessionId);
                    releaseSessionEffects(se);
                    // Re-enable the global fallback if this was the last player session
                    if (isRunning) syncActiveDeviceAndApply();
                }
            }
        };
        IntentFilter sf = new IntentFilter();
        sf.addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION);
        sf.addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(sessionReceiver, sf, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(sessionReceiver, sf);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            releaseAllEffects();
            isRunning = false;
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        if (intent != null && intent.hasExtra("deviceKey") && intent.getBooleanExtra("fromUi", false)) {
            String key = intent.getStringExtra("deviceKey");
            String name = intent.getStringExtra("deviceName");
            boolean enabled = intent.getBooleanExtra("enabled", true);
            float balanceDb = intent.getFloatExtra("balanceDb", 0f);
            float boostDb = intent.getFloatExtra("boostDb", 0f);
            boolean limiterOn = intent.getBooleanExtra("limiter", true);
            String preset = intent.getStringExtra("preset");
            if (key != null && !"speaker".equals(key)) {
                saveProfile(this, key, name, enabled, balanceDb, boostDb, limiterOn, preset);
            }
        }

        isRunning = true;
        syncActiveDeviceAndApply();
        return START_STICKY;
    }

    private void syncActiveDeviceAndApply() {
        DeviceInfoSnapshot snap = detectActiveOutput(this);
        currentDeviceKey = snap.key;
        currentDeviceName = snap.name;
        isHeadphoneConnected = snap.isHeadphone;

        if (!snap.isHeadphone) {
            releaseAllEffects();
            startForegroundWithNotif("Waiting for headphones…");
        } else {
            JSONObject prof = loadProfile(this, snap.key);
            String displayName = prof.optString("deviceName", snap.name);
            if (displayName.isEmpty()) displayName = snap.name;
            currentDeviceName = displayName;

            boolean enabled = prof.optBoolean("enabled", true);
            float balanceDb = (float) prof.optDouble("balanceDb", 0.0);
            float boostDb = (float) prof.optDouble("boostDb", 0.0);
            boolean limiterOn = prof.optBoolean("limiter", true);

            if (!enabled) {
                releaseAllEffects();
                startForegroundWithNotif(displayName + " · Paused");
            } else {
                applyEffectsToAllSessions(balanceDb, boostDb, limiterOn);
                String balStr = Math.abs(balanceDb) < 0.05f ? "Center" : String.format(java.util.Locale.US, "%+.1f dB", balanceDb);
                String summary = String.format(
                    java.util.Locale.US,
                    "%s · Bal %s · Boost +%d dB",
                    displayName, balStr, Math.round(boostDb)
                );
                startForegroundWithNotif(summary);
            }
        }

        Intent bcast = new Intent(ACTION_DEVICE_CHANGED);
        bcast.setPackage(getPackageName());
        sendBroadcast(bcast);
    }

    private void startForegroundWithNotif(String summary) {
        Intent openIntent = new Intent(this, MainActivity.class);
        openIntent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
            this, 1, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Intent stopIntent = new Intent(this, AudioEngineService.class);
        stopIntent.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(
            this, 2, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        Notification notif = new Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("SoundPulse")
            .setContentText(summary)
            .setContentIntent(openPi)
            .addAction(new Notification.Action.Builder(null, "Turn Off", stopPi).build())
            .setOngoing(true)
            .build();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(101, notif);
        }
    }

    private void applyEffectsToAllSessions(float balanceDb, float boostDb, boolean limiterOn) {
        lastError = "";
        boolean anyDp = false;
        boolean anyLe = false;

        float clampedBal = Math.max(-10.0f, Math.min(10.0f, balanceDb));
        boolean needBalance = Math.abs(clampedBal) >= 0.05f;
        boolean needBoost = boostDb > 0.05f;

        // If at Center (0.0 dB) AND 0 dB boost, release all DSP effects so native sound / Dolby / OReality is 100% untouched
        if (!needBalance && !needBoost) {
            releaseAllEffects();
            return;
        }

        // Pure channel balance: ATTENUATE the opposite ear only, never boost either ear.
        // (Boosting one ear by +dB pushes loud masters past 0 dBFS -> clipping, which
        //  flattens kick/bass transients and makes the sound hollow.)
        //  +X dB => left -X dB, right untouched.  -X dB => right -X dB, left untouched.
        float leftDb = clampedBal > 0 ? -clampedBal : 0f;
        float rightDb = clampedBal < 0 ? clampedBal : 0f;

        // Process each audio path exactly once. If a player has opened its own session,
        // do NOT also process the global output mix (session 0): that applied the
        // balance twice and interferes with the phone's own sound effects
        // (Dolby / OReality / Samsung EQ). Session 0 is only a fallback.
        boolean hasAppSessions = false;
        for (Integer k : sessionMap.keySet()) {
            if (k != null && k != 0) { hasAppSessions = true; break; }
        }

        for (Map.Entry<Integer, SessionEffects> entry : sessionMap.entrySet()) {
            int sid = entry.getKey();
            SessionEffects se = entry.getValue();
            if (se == null) {
                se = new SessionEffects();
                entry.setValue(se);
            }
            if (sid == 0 && hasAppSessions) {
                releaseSessionEffects(se);
                continue;
            }

            // Only attach DynamicsProcessing when balance != 0 (pure gain only — NO PreEq, NO Mbc, NO PostEq!)
            // Limiter only enabled when boosting volume (> 0 dB) so normal dynamics/bass are never squashed
            try {
                if (needBalance) {
                    boolean wantLimiter = needBoost && limiterOn;
                    if (se.dp != null && se.dpHasLimiter != wantLimiter) {
                        se.dp.setEnabled(false);
                        se.dp.release();
                        se.dp = null;
                    }
                    if (se.dp == null) {
                        DynamicsProcessing.Config.Builder cfg = new DynamicsProcessing.Config.Builder(
                            // No EQ/MBC bands are used, so take the short-block, low-latency variant
                            DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                            2,
                            false, 0,
                            false, 0,
                            false, 0,
                            wantLimiter
                        );
                        se.dp = new DynamicsProcessing(0, sid, cfg.build());
                        se.dpHasLimiter = wantLimiter;
                    }
                    se.dp.setEnabled(true);
                    se.dp.setInputGainbyChannel(0, leftDb);
                    se.dp.setInputGainbyChannel(1, rightDb);

                    if (wantLimiter) {
                        DynamicsProcessing.Limiter limiter = new DynamicsProcessing.Limiter(
                            true, true, 0, 1.0f, 60.0f, 4.0f, -0.5f, 0.0f
                        );
                        se.dp.setLimiterAllChannelsTo(limiter);
                    }
                    anyDp = true;
                } else if (se.dp != null) {
                    se.dp.setEnabled(false);
                    se.dp.release();
                    se.dp = null;
                }
            } catch (Throwable t) {
                if (sid == 0 && lastError.isEmpty()) {
                    lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                }
            }

            try {
                int millibels = Math.max(0, Math.min(2000, Math.round(boostDb * 100f)));
                if (millibels > 0) {
                    if (se.le == null) {
                        se.le = new LoudnessEnhancer(sid);
                    }
                    se.le.setTargetGain(millibels);
                    se.le.setEnabled(true);
                    anyLe = true;
                } else if (se.le != null) {
                    se.le.setEnabled(false);
                    se.le.release();
                    se.le = null;
                }
            } catch (Throwable t) {
                if (sid == 0 && lastError.isEmpty()) {
                    lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                }
            }
        }

        dpAttached = anyDp;
        leAttached = anyLe;
    }

    private void releaseSessionEffects(SessionEffects se) {
        if (se == null) return;
        try {
            if (se.dp != null) {
                se.dp.setEnabled(false);
                se.dp.release();
                se.dp = null;
            }
        } catch (Throwable ignored) {}
        try {
            if (se.le != null) {
                se.le.setEnabled(false);
                se.le.release();
                se.le = null;
            }
        } catch (Throwable ignored) {}
    }

    private void releaseAllEffects() {
        dpAttached = false;
        leAttached = false;
        for (SessionEffects se : sessionMap.values()) {
            releaseSessionEffects(se);
        }
    }

    private void createChannel() {
        NotificationChannel ch = new NotificationChannel(
            CHANNEL_ID,
            "SoundPulse Audio Engine",
            NotificationManager.IMPORTANCE_LOW
        );
        ch.setDescription("Applies per-headphone channel balance & volume boost.");
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    @Override
    public void onDestroy() {
        if (audioManager != null && deviceCallback != null) {
            audioManager.unregisterAudioDeviceCallback(deviceCallback);
        }
        if (sessionReceiver != null) {
            try { unregisterReceiver(sessionReceiver); } catch (Throwable ignored) {}
        }
        releaseAllEffects();
        isRunning = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
