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
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.provider.Settings;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.media.audiofx.LoudnessEnhancer;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

public class AudioEngineService extends Service {
    public static final String CHANNEL_ID = "soundpulse_engine";
    public static final String ACTION_APPLY = "com.soundpulse.app.APPLY";
    public static final String ACTION_STOP = "com.soundpulse.app.STOP";
    public static final String ACTION_DEVICE_CHANGED = "com.soundpulse.app.DEVICE_CHANGED";
    public static final String PREFS_NAME = "soundpulse_profiles";

    public static volatile boolean isRunning = false;
    private static volatile AudioEngineService instance;
    /** Set when the UI asks the engine to start, so the UI does not flash "off" before onStartCommand runs. */
    public static volatile long startRequestedAt = 0L;

    public static boolean isEngineOn() {
        return isRunning || (System.currentTimeMillis() - startRequestedAt < 3000L);
    }

    /** Re-reads the saved profile and applies it, if the engine is running. Returns false if it is not. */
    public static boolean reapplyIfRunning() {
        final AudioEngineService s = instance;
        if (s == null || !isRunning) return false;
        s.mainHandler.post(s::syncActiveDeviceAndApply);
        return true;
    }

    /**
     * Fixes what used to need a force stop, without stopping the sound: effects that died or lost
     * control are made again, and music-app sessions that may have ended without saying so are
     * forgotten. For opening the app, headphones connecting and the tile turning SoundPulse on;
     * never for slider moves (rebuilding mid-song brought back the cracks).
     */
    public static boolean repairIfRunning() {
        final AudioEngineService s = instance;
        if (s == null || !isRunning) return false;
        s.mainHandler.post(s::repair);
        return true;
    }

    static void refreshTile(Context ctx) {
        try {
            android.service.quicksettings.TileService.requestListeningState(
                ctx, new android.content.ComponentName(ctx, SoundPulseTileService.class));
        } catch (Throwable ignored) {}
    }
    public static volatile boolean dpAttached = false;
    public static volatile boolean leAttached = false;
    public static volatile boolean isHeadphoneConnected = false;
    public static volatile String currentDeviceKey = "speaker";
    public static volatile String currentDeviceName = "Phone Speaker";
    public static volatile String lastError = "";

    private static class SessionEffects {
        DynamicsProcessing dp;
        LoudnessEnhancer le;
        Boolean limiterEnabled = null; // last limiter state pushed to dp
        float curLeftDb = 0f;          // gain currently applied (ramps toward target)
        float curRightDb = 0f;
        int curMb = 0;
        long openedAt = 0L;            // when a music app announced this session (elapsedRealtime)
    }

    // Wavelet-style engine: effects are attached ONCE per session and then only their
    // parameters change. They are never toggled off/on or rebuilt during playback
    // (that caused the cracks on track change / seek). Every gain change is ramped,
    // so new effects fade in instead of starting at full boost.
    private static final long RAMP_TICK_MS = 20L;
    private static final float RAMP_STEP_DB = 0.5f;   // balance: 0.5 dB per tick
    private static final int RAMP_STEP_MB = 100;      // boost: 1 dB per tick (15 dB ≈ 300 ms)
    private static final long VIDEO_MODE_DEBOUNCE_MS = 1500L;

    private final Map<Integer, SessionEffects> sessionMap = new HashMap<>();
    private AudioManager audioManager;
    private AudioDeviceCallback deviceCallback;
    private AudioManager.AudioPlaybackCallback playbackCallback;
    private BroadcastReceiver sessionReceiver;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int lastPlaybackCount = 0;
    private long runStartedAt = 0L;    // when playback last started after a stop (elapsedRealtime)
    private final Runnable repairTask = this::repair;
    private volatile boolean videoMixMode = false;
    private boolean pendingVideoMode = false;
    private boolean videoModePending = false;

    // Targets the ramp moves every session toward.
    private float tgtLeftDb = 0f;
    private float tgtRightDb = 0f;
    private int tgtMb = 0;
    private boolean tgtNeedDp = false;
    private boolean tgtLimiter = false;

    private final Runnable videoModeCommitTask = () -> {
        videoModePending = false;
        if (pendingVideoMode == videoMixMode) return;
        videoMixMode = pendingVideoMode;
        // Global (session 0) effects exist only in Video mode.
        if (!videoMixMode) releaseSessionEffects(sessionMap.get(0));
        reapplyFromProfile();
    };

    private final Runnable rampTask = new Runnable() {
        @Override
        public void run() {
            boolean more = false;
            boolean anyDp = false;
            boolean anyLe = false;
            for (SessionEffects se : sessionMap.values()) {
                if (se == null) continue;
                if (se.dp != null) {
                    se.curLeftDb = stepToward(se.curLeftDb, tgtLeftDb, RAMP_STEP_DB);
                    se.curRightDb = stepToward(se.curRightDb, tgtRightDb, RAMP_STEP_DB);
                    try {
                        se.dp.setInputGainbyChannel(0, se.curLeftDb);
                        se.dp.setInputGainbyChannel(1, se.curRightDb);
                    } catch (Throwable ignored) {}
                    if (se.curLeftDb != tgtLeftDb || se.curRightDb != tgtRightDb) {
                        more = true;
                    } else if (!tgtNeedDp) {
                        // Faded back to 0 dB: detach so native sound / Dolby is untouched.
                        releaseDp(se);
                    }
                    if (se.dp != null) anyDp = true;
                }
                if (se.le != null) {
                    int diff = tgtMb - se.curMb;
                    se.curMb = Math.abs(diff) <= RAMP_STEP_MB ? tgtMb : se.curMb + (diff > 0 ? RAMP_STEP_MB : -RAMP_STEP_MB);
                    try {
                        se.le.setTargetGain(se.curMb);
                    } catch (Throwable ignored) {}
                    if (se.curMb != tgtMb) {
                        more = true;
                    } else if (tgtMb == 0) {
                        releaseLe(se);
                    }
                    if (se.le != null) anyLe = true;
                }
            }
            dpAttached = anyDp;
            leAttached = anyLe;
            if (more) mainHandler.postDelayed(this, RAMP_TICK_MS);
        }
    };

    private static float stepToward(float cur, float tgt, float step) {
        float diff = tgt - cur;
        if (Math.abs(diff) <= step) return tgt;
        return cur + Math.signum(diff) * step;
    }

    private void startRamp() {
        mainHandler.removeCallbacks(rampTask);
        mainHandler.post(rampTask);
    }

    private void reapplyFromProfile() {
        if (!isRunning || !isHeadphoneConnected) return;
        JSONObject prof = loadProfile(this, currentDeviceKey);
        if (!prof.optBoolean("enabled", true)) return;
        applyEffectsToAllSessions(
            (float) prof.optDouble("balanceDb", 0.0),
            (float) prof.optDouble("boostDb", 0.0),
            prof.optBoolean("limiter", true)
        );
    }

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
            String norm = prod.toLowerCase(java.util.Locale.US).replaceAll("\\s+", " ");
            return new DeviceInfoSnapshot("bt:" + norm, prod, true);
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
            Map<String, JSONObject> dedup = new java.util.LinkedHashMap<>();
            for (Map.Entry<String, ?> entry : sp.getAll().entrySet()) {
                if (entry.getKey().startsWith("prof_") && entry.getValue() instanceof String) {
                    JSONObject obj = new JSONObject((String) entry.getValue());
                    if (!obj.has("deviceKey")) obj.put("deviceKey", entry.getKey().substring(5));
                    String nameKey = obj.optString("deviceName", obj.optString("deviceKey", ""))
                        .trim().toLowerCase(java.util.Locale.US);
                    JSONObject prev = dedup.get(nameKey);
                    if (prev == null || obj.optLong("updatedAt", 0L) >= prev.optLong("updatedAt", 0L)) {
                        dedup.put(nameKey, obj);
                    }
                }
            }
            for (JSONObject obj : dedup.values()) arr.put(obj);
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
        instance = this;
        super.onCreate();
        createChannel();
        sessionMap.put(0, new SessionEffects());

        audioManager = getSystemService(AudioManager.class);
        if (audioManager != null) {
            deviceCallback = new AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                    syncActiveDeviceAndApply();
                    // Headphones just connected: start clean, as a force stop did. The delay also lets
                    // a Bluetooth headset report its real name, so its own profile is found.
                    mainHandler.removeCallbacks(repairTask);
                    mainHandler.postDelayed(repairTask, 1500L);
                }

                @Override
                public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
                    syncActiveDeviceAndApply();
                }
            };
            audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler);

            playbackCallback = new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    evaluatePlayback(configs, false);
                }
            };
            audioManager.registerAudioPlaybackCallback(playbackCallback, mainHandler);
        }

        sessionReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) return;
                String action = intent.getAction();
                int sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, 0);
                if (sessionId <= 0) return;

                if (AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                    // A music app announced its session: process that session only
                    // (no global session 0 on top of it, which doubled the boost).
                    mainHandler.removeCallbacks(videoModeCommitTask);
                    videoModePending = false;
                    pendingVideoMode = false;
                    if (videoMixMode) {
                        videoMixMode = false;
                        releaseSessionEffects(sessionMap.get(0));
                    }
                    SessionEffects known = sessionMap.get(sessionId);
                    if (known == null) {
                        known = new SessionEffects();
                        sessionMap.put(sessionId, known);
                    }
                    known.openedAt = SystemClock.elapsedRealtime();
                    syncActiveDeviceAndApply();
                } else if (AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                    SessionEffects se = sessionMap.remove(sessionId);
                    releaseSessionEffects(se);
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
            startRequestedAt = 0L;
            Intent stopped = new Intent(ACTION_DEVICE_CHANGED);
            stopped.setPackage(getPackageName());
            sendBroadcast(stopped);
            refreshTile(this);
            LinkProvider.announce(this);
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

        boolean wasRunning = isRunning;
        isRunning = true;
        if (!wasRunning && audioManager != null) {
            // Something may already be playing (e.g. Hotstar before SoundPulse started):
            // pick Music/Video mode now instead of waiting for the next playback change.
            try {
                evaluatePlayback(audioManager.getActivePlaybackConfigurations(), true);
            } catch (Throwable ignored) {}
        }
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
        refreshTile(this);
        LinkProvider.announce(this);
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

        float clampedBal = Math.max(-10.0f, Math.min(10.0f, balanceDb));
        boolean needBalance = Math.abs(clampedBal) >= 0.05f;
        boolean needBoost = boostDb > 0.05f;

        // Targets. At Center + 0 dB boost the ramp fades everything to 0 and then
        // releases the effects, so native sound / Dolby / OReality is untouched.
        // Constant-loudness symmetric pan (-10.0 to +10.0 dB => -5.0 to +5.0 dB per ear).
        tgtNeedDp = needBalance;
        tgtLeftDb = needBalance ? -clampedBal / 2.0f : 0f;
        tgtRightDb = needBalance ? clampedBal / 2.0f : 0f;
        tgtMb = needBoost ? Math.max(0, Math.min(2000, Math.round(boostDb * 100f))) : 0;
        // Limiter only enabled when boosting volume (> 0 dB) so normal dynamics/bass are never squashed.
        tgtLimiter = needBoost && limiterOn;

        boolean anyDp = false;
        boolean anyLe = false;
        for (Map.Entry<Integer, SessionEffects> entry : sessionMap.entrySet()) {
            int sid = entry.getKey();
            SessionEffects se = entry.getValue();
            if (se == null) {
                se = new SessionEffects();
                entry.setValue(se);
            }

            // Session 0 (global mix) is only used in Video mode; music apps get their own session.
            if (sid == 0 && !videoMixMode) {
                releaseSessionEffects(se);
                continue;
            }

            // DynamicsProcessing: pure gain only — NO PreEq, NO Mbc, NO PostEq.
            // The limiter stage is always present but only ENABLED while boosting, so
            // toggling boost never rebuilds the effect mid-song.
            try {
                if (needBalance && se.dp == null) {
                    se.dp = createDp(sid);
                    se.curLeftDb = 0f;
                    se.curRightDb = 0f;
                    se.limiterEnabled = null;
                    se.dp.setInputGainbyChannel(0, 0f);
                    se.dp.setInputGainbyChannel(1, 0f);
                }
                if (se.dp != null) {
                    if (se.limiterEnabled == null || se.limiterEnabled != tgtLimiter) {
                        se.dp.setLimiterAllChannelsTo(new DynamicsProcessing.Limiter(
                            true, tgtLimiter, 0, 1.0f, 60.0f, 4.0f, -0.5f, 0.0f
                        ));
                        se.limiterEnabled = tgtLimiter;
                    }
                    if (!se.dp.getEnabled()) se.dp.setEnabled(true);
                    anyDp = true;
                }
            } catch (Throwable t) {
                releaseDp(se);
                if (lastError.isEmpty()) lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            }

            // LoudnessEnhancer starts at 0 mB and fades up to the target (no loud burst).
            try {
                if (needBoost && se.le == null) {
                    se.le = new LoudnessEnhancer(sid);
                    se.le.setTargetGain(0);
                    se.curMb = 0;
                }
                if (se.le != null) {
                    if (!se.le.getEnabled()) se.le.setEnabled(true);
                    anyLe = true;
                }
            } catch (Throwable t) {
                releaseLe(se);
                if (lastError.isEmpty()) lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }

        dpAttached = anyDp;
        leAttached = anyLe;
        startRamp();
    }

    private DynamicsProcessing createDp(int sid) {
        boolean useVideoEngine = (sid == 0 && videoMixMode);
        String mfg = Build.MANUFACTURER != null ? Build.MANUFACTURER.toLowerCase(java.util.Locale.US) : "";
        boolean isXiaomi = mfg.contains("xiaomi") || mfg.contains("redmi") || mfg.contains("poco");
        int variant = (useVideoEngine && !isXiaomi)
            ? DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION
            : DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION;
        int priority = useVideoEngine ? Integer.MAX_VALUE : 0;
        try {
            return new DynamicsProcessing(priority, sid, new DynamicsProcessing.Config.Builder(
                variant, 2, false, 0, false, 0, false, 0, true
            ).build());
        } catch (Throwable err) {
            return new DynamicsProcessing(0, sid, new DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, false, 0, false, 0, false, 0, true
            ).build());
        }
    }

    /**
     * Decides Music vs Video mode from the current players. {@code immediate} skips the
     * debounce: used when the engine starts while something is already playing, because
     * the playback callback only fires on changes and would otherwise never switch modes.
     */
    private void evaluatePlayback(List<AudioPlaybackConfiguration> configs, boolean immediate) {
        int count = configs != null ? configs.size() : 0;
        boolean hasMovie = false;
        boolean sidReadable = count > 0;
        boolean unannouncedPlayer = false;
        if (configs != null) {
            for (AudioPlaybackConfiguration cfg : configs) {
                try {
                    AudioAttributes attrs = cfg.getAudioAttributes();
                    if (attrs != null && attrs.getContentType() == AudioAttributes.CONTENT_TYPE_MOVIE) {
                        hasMovie = true;
                    }
                } catch (Throwable ignored) {}
                try {
                    int sid = (Integer) AudioPlaybackConfiguration.class
                        .getMethod("getSessionId")
                        .invoke(cfg);
                    if (sid <= 0) sidReadable = false;
                    else if (!sessionMap.containsKey(sid)) unannouncedPlayer = true;
                } catch (Throwable ignored) {
                    sidReadable = false;
                }
            }
        }

        // Track change / seek briefly drops playback to 0 players: keep the
        // current mode (and the effects) untouched instead of flipping.
        if (count > 0) {
            boolean announced = hasAnnouncedSession();
            boolean desired = hasMovie
                || (sidReadable ? unannouncedPlayer : !announced);
            if (immediate) {
                mainHandler.removeCallbacks(videoModeCommitTask);
                videoModePending = false;
                if (desired != videoMixMode) {
                    videoMixMode = desired;
                    if (!videoMixMode) releaseSessionEffects(sessionMap.get(0));
                }
            } else if (desired != videoMixMode) {
                if (!videoModePending || pendingVideoMode != desired) {
                    pendingVideoMode = desired;
                    mainHandler.removeCallbacks(videoModeCommitTask);
                    videoModePending = false;
                    mainHandler.postDelayed(videoModeCommitTask, VIDEO_MODE_DEBOUNCE_MS);
                    videoModePending = true;
                }
            } else {
                mainHandler.removeCallbacks(videoModeCommitTask);
                videoModePending = false;
            }
            if (lastPlaybackCount == 0) runStartedAt = SystemClock.elapsedRealtime();
            // Playback (re)started: make sure effects exist and still work (another app or an
            // audio-server restart can take them over). Live, working effects are not touched.
            if (lastPlaybackCount == 0 && !immediate) {
                dropDeadEffects();
                reapplyFromProfile();
            }
        } else {
            mainHandler.removeCallbacks(videoModeCommitTask);
            videoModePending = false;
        }
        lastPlaybackCount = count;
    }

    private boolean hasAnnouncedSession() {
        for (Integer sid : sessionMap.keySet()) {
            if (sid != null && sid > 0) return true;
        }
        return false;
    }

    /** An effect still does its job only while it has control of the sound; a dead one throws. */
    private static boolean works(AudioEffect e) {
        try {
            return e.hasControl();
        } catch (Throwable t) {
            return false;
        }
    }

    /** Lets go of effects that lost control or died, so the next apply makes fresh ones (they fade in). */
    private void dropDeadEffects() {
        for (SessionEffects se : sessionMap.values()) {
            if (se == null) continue;
            if (se.dp != null && !works(se.dp)) releaseDp(se);
            if (se.le != null && !works(se.le)) releaseLe(se);
        }
    }

    private void repair() {
        if (!isRunning) return;
        boolean playing = lastPlaybackCount > 0;
        Iterator<Map.Entry<Integer, SessionEffects>> it = sessionMap.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, SessionEffects> e = it.next();
            if (e.getKey() == null || e.getKey() <= 0) continue;
            SessionEffects se = e.getValue();
            // Announced before the current playback began (5 s grace): its app may have closed or
            // been swiped away without saying so, which kept Video mode off until a force stop.
            if (!playing || se == null || se.openedAt < runStartedAt - 5000L) {
                releaseSessionEffects(se);
                it.remove();
            }
        }
        dropDeadEffects();
        if (audioManager != null) {
            try {
                evaluatePlayback(audioManager.getActivePlaybackConfigurations(), true);
            } catch (Throwable ignored) {}
        }
        syncActiveDeviceAndApply();
    }

    private static void releaseDp(SessionEffects se) {
        if (se == null || se.dp == null) return;
        try {
            se.dp.setEnabled(false);
            se.dp.release();
        } catch (Throwable ignored) {}
        se.dp = null;
        se.limiterEnabled = null;
        se.curLeftDb = 0f;
        se.curRightDb = 0f;
    }

    private static void releaseLe(SessionEffects se) {
        if (se == null || se.le == null) return;
        try {
            se.le.setEnabled(false);
            se.le.release();
        } catch (Throwable ignored) {}
        se.le = null;
        se.curMb = 0;
    }

    private void releaseSessionEffects(SessionEffects se) {
        releaseDp(se);
        releaseLe(se);
    }

    private void releaseAllEffects() {
        mainHandler.removeCallbacks(rampTask);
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
        if (audioManager != null && playbackCallback != null) {
            audioManager.unregisterAudioPlaybackCallback(playbackCallback);
        }
        mainHandler.removeCallbacks(rampTask);
        mainHandler.removeCallbacks(videoModeCommitTask);
        mainHandler.removeCallbacks(repairTask);
        if (sessionReceiver != null) {
            try { unregisterReceiver(sessionReceiver); } catch (Throwable ignored) {}
        }
        releaseAllEffects();
        isRunning = false;
        if (instance == this) instance = null;
        refreshTile(this);
        LinkProvider.announce(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
