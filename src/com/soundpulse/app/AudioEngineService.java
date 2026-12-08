package com.soundpulse.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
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
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AudioEngineService extends Service {
    public static final String CHANNEL_ID = "soundpulse_engine";
    public static final String ACTION_APPLY = "com.soundpulse.app.APPLY";
    public static final String ACTION_STOP = "com.soundpulse.app.STOP";
    public static final String ACTION_DEVICE_CHANGED = "com.soundpulse.app.DEVICE_CHANGED";
    public static final String ACTION_APPS_CHANGED = "com.soundpulse.app.APPS_CHANGED";
    public static final String PREFS_NAME = "soundpulse_profiles";

    /** Package of the app currently playing (null if none / unknown). Read by the UI. */
    public static volatile String nowPlayingPkg = null;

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
        Boolean limiterEnabled = null; // last limiter state pushed to dp
        float curLeftDb = 0f;          // gain currently applied (ramps toward target)
        float curRightDb = 0f;
        int curMb = 0;
        // Per-session targets (each app can have its own settings).
        float tgtLeftDb = 0f;
        float tgtRightDb = 0f;
        int tgtMb = 0;
        boolean needDp = false;
        boolean limiter = false;
        String pkg = null;             // app that owns this session (announced sessions)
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
    private volatile boolean videoMixMode = false;
    private boolean pendingVideoMode = false;
    private boolean videoModePending = false;

    // App detection (music apps: session broadcast; video apps: media sessions via
    // Notification access).
    private volatile String videoAppPkg = null;   // app played through global session 0
    private String lastAnnouncedPkg = null;
    private MediaSessionManager mediaSessionManager;
    private MediaSessionManager.OnActiveSessionsChangedListener activeSessionsListener;
    private boolean mediaListening = false;
    private final List<MediaController> watchedControllers = new ArrayList<>();
    private final MediaController.Callback controllerCallback = new MediaController.Callback() {
        @Override
        public void onPlaybackStateChanged(PlaybackState state) {
            scheduleAppDetect(150);
        }
    };
    private final Runnable appDetectTask = this::detectApps;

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
                    se.curLeftDb = stepToward(se.curLeftDb, se.tgtLeftDb, RAMP_STEP_DB);
                    se.curRightDb = stepToward(se.curRightDb, se.tgtRightDb, RAMP_STEP_DB);
                    try {
                        se.dp.setInputGainbyChannel(0, se.curLeftDb);
                        se.dp.setInputGainbyChannel(1, se.curRightDb);
                    } catch (Throwable ignored) {}
                    if (se.curLeftDb != se.tgtLeftDb || se.curRightDb != se.tgtRightDb) {
                        more = true;
                    } else if (!se.needDp) {
                        // Faded back to 0 dB: detach so native sound / Dolby is untouched.
                        releaseDp(se);
                    }
                    if (se.dp != null) anyDp = true;
                }
                if (se.le != null) {
                    int diff = se.tgtMb - se.curMb;
                    se.curMb = Math.abs(diff) <= RAMP_STEP_MB ? se.tgtMb : se.curMb + (diff > 0 ? RAMP_STEP_MB : -RAMP_STEP_MB);
                    try {
                        se.le.setTargetGain(se.curMb);
                    } catch (Throwable ignored) {}
                    if (se.curMb != se.tgtMb) {
                        more = true;
                    } else if (se.tgtMb == 0) {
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
        applyEffectsToAllSessions();
    }

    // ===== Per-app rules (stored per headphone) =====
    // prefs "apps_<deviceKey>" = { "<pkg>": { enabled, mode: "follow"|"custom",
    //                                         balanceDb, boostDb, isNew, addedAt, lastSeen } }

    public static JSONObject loadAppRules(Context ctx, String deviceKey) {
        try {
            String raw = ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString("apps_" + deviceKey, null);
            if (raw != null) return new JSONObject(raw);
        } catch (Exception ignored) {}
        return new JSONObject();
    }

    public static void saveAppRules(Context ctx, String deviceKey, JSONObject rules) {
        if (deviceKey == null || "speaker".equals(deviceKey)) return;
        ctx.getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
            .edit()
            .putString("apps_" + deviceKey, rules.toString())
            .apply();
    }

    /** Adds the app to this headphone's list if missing. Returns true if it was new. */
    public static boolean recordApp(Context ctx, String deviceKey, String pkg, boolean auto) {
        if (deviceKey == null || "speaker".equals(deviceKey) || pkg == null || pkg.isEmpty()) return false;
        if (pkg.equals(ctx.getPackageName())) return false;
        try {
            JSONObject rules = loadAppRules(ctx, deviceKey);
            JSONObject r = rules.optJSONObject(pkg);
            boolean added = false;
            long now = System.currentTimeMillis();
            if (r == null) {
                r = new JSONObject();
                r.put("enabled", true);
                r.put("mode", "follow");
                r.put("balanceDb", 0.0);
                r.put("boostDb", 0.0);
                r.put("isNew", auto);
                r.put("addedAt", now);
                added = true;
            }
            if (auto) r.put("lastSeen", now);
            rules.put(pkg, r);
            saveAppRules(ctx, deviceKey, rules);
            return added;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean hasNotificationAccess(Context ctx) {
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            return nm != null && nm.isNotificationListenerAccessGranted(
                new ComponentName(ctx, MediaListenerService.class));
        } catch (Throwable t) {
            return false;
        }
    }

    private void ensureMediaListener() {
        if (mediaListening || !hasNotificationAccess(this)) return;
        try {
            if (mediaSessionManager == null) mediaSessionManager = getSystemService(MediaSessionManager.class);
            if (mediaSessionManager == null) return;
            ComponentName comp = new ComponentName(this, MediaListenerService.class);
            activeSessionsListener = controllers -> {
                watchControllers(controllers);
                scheduleAppDetect(100);
            };
            mediaSessionManager.addOnActiveSessionsChangedListener(activeSessionsListener, comp, mainHandler);
            mediaListening = true;
            watchControllers(mediaSessionManager.getActiveSessions(comp));
        } catch (Throwable ignored) {
            mediaListening = false;
        }
    }

    private void watchControllers(List<MediaController> controllers) {
        for (MediaController c : watchedControllers) {
            try { c.unregisterCallback(controllerCallback); } catch (Throwable ignored) {}
        }
        watchedControllers.clear();
        if (controllers == null) return;
        for (MediaController c : controllers) {
            try {
                c.registerCallback(controllerCallback, mainHandler);
                watchedControllers.add(c);
            } catch (Throwable ignored) {}
        }
    }

    private void stopMediaListener() {
        watchControllers(null);
        if (mediaListening && mediaSessionManager != null && activeSessionsListener != null) {
            try { mediaSessionManager.removeOnActiveSessionsChangedListener(activeSessionsListener); } catch (Throwable ignored) {}
        }
        mediaListening = false;
    }

    /** Packages whose media session is currently playing (needs Notification access). */
    private List<String> playingMediaPackages() {
        List<String> out = new ArrayList<>();
        ensureMediaListener();
        if (!mediaListening || mediaSessionManager == null) return out;
        try {
            List<MediaController> list = mediaSessionManager.getActiveSessions(
                new ComponentName(this, MediaListenerService.class));
            for (MediaController c : list) {
                PlaybackState st = c.getPlaybackState();
                if (st == null) continue;
                int s = st.getState();
                if (s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING) {
                    String p = c.getPackageName();
                    if (p != null && !p.equals(getPackageName()) && !out.contains(p)) out.add(p);
                }
            }
        } catch (Throwable ignored) {
            stopMediaListener();
        }
        return out;
    }

    private void scheduleAppDetect(long delayMs) {
        mainHandler.removeCallbacks(appDetectTask);
        mainHandler.postDelayed(appDetectTask, delayMs);
    }

    private void detectApps() {
        if (!isRunning || !isHeadphoneConnected) {
            setNowPlaying(null);
            return;
        }
        Set<String> announced = new HashSet<>();
        for (Map.Entry<Integer, SessionEffects> e : sessionMap.entrySet()) {
            if (e.getKey() > 0 && e.getValue() != null && e.getValue().pkg != null) announced.add(e.getValue().pkg);
        }
        List<String> playing = playingMediaPackages();
        boolean appsChanged = false;
        for (String p : playing) {
            if (recordApp(this, currentDeviceKey, p, true)) appsChanged = true;
        }

        String nextVideoPkg = null;
        for (String p : playing) {
            if (!announced.contains(p)) { nextVideoPkg = p; break; }
        }

        String np;
        if (!playing.isEmpty()) np = playing.get(0);
        else if (mediaListening) np = null;
        else np = lastPlaybackCount > 0 ? (videoMixMode ? null : lastAnnouncedPkg) : null;

        boolean videoChanged = !eq(nextVideoPkg, videoAppPkg);
        videoAppPkg = nextVideoPkg;
        if (videoChanged && videoMixMode) applyEffectsToAllSessions();

        boolean npChanged = setNowPlaying(np);
        if (npChanged) refreshNotification();
        if (appsChanged || npChanged) broadcastAppsChanged();
    }

    private boolean setNowPlaying(String pkg) {
        if (eq(pkg, nowPlayingPkg)) return false;
        nowPlayingPkg = pkg;
        return true;
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private void broadcastAppsChanged() {
        Intent b = new Intent(ACTION_APPS_CHANGED);
        b.setPackage(getPackageName());
        sendBroadcast(b);
    }

    private String appLabel(String pkg) {
        if (pkg == null) return null;
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Throwable t) {
            return pkg;
        }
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
            .remove("apps_" + deviceKey)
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
            audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler);

            playbackCallback = new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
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
                        if (desired != videoMixMode) {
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
                        // Playback (re)started: make sure effects exist. This only creates
                        // missing effects / updates params; it never toggles live ones.
                        if (lastPlaybackCount == 0) reapplyFromProfile();
                    } else {
                        mainHandler.removeCallbacks(videoModeCommitTask);
                        videoModePending = false;
                    }
                    lastPlaybackCount = count;
                    // Which app is playing? (media session state can lag the audio track a bit)
                    scheduleAppDetect(250);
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
                    SessionEffects se = sessionMap.get(sessionId);
                    if (se == null) {
                        se = new SessionEffects();
                        sessionMap.put(sessionId, se);
                    }
                    String pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME);
                    if (pkg != null && !pkg.isEmpty() && !pkg.equals(getPackageName())) {
                        se.pkg = pkg;
                        lastAnnouncedPkg = pkg;
                        if (isHeadphoneConnected && recordApp(AudioEngineService.this, currentDeviceKey, pkg, true)) {
                            broadcastAppsChanged();
                        }
                    }
                    syncActiveDeviceAndApply();
                    scheduleAppDetect(300);
                } else if (AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION.equals(action)) {
                    SessionEffects se = sessionMap.remove(sessionId);
                    releaseSessionEffects(se);
                    scheduleAppDetect(300);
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
        boolean deviceChanged = !snap.key.equals(currentDeviceKey);
        currentDeviceKey = snap.key;
        currentDeviceName = snap.name;
        isHeadphoneConnected = snap.isHeadphone;

        if (!snap.isHeadphone) {
            releaseAllEffects();
        } else {
            JSONObject prof = loadProfile(this, snap.key);
            String displayName = prof.optString("deviceName", snap.name);
            if (displayName.isEmpty()) displayName = snap.name;
            currentDeviceName = displayName;
            if (deviceChanged && lastAnnouncedPkg != null) {
                recordApp(this, snap.key, lastAnnouncedPkg, true);
            }

            if (!prof.optBoolean("enabled", true)) {
                releaseAllEffects();
            } else {
                applyEffectsToAllSessions();
            }
        }
        refreshNotification();

        Intent bcast = new Intent(ACTION_DEVICE_CHANGED);
        bcast.setPackage(getPackageName());
        sendBroadcast(bcast);
        if (deviceChanged) broadcastAppsChanged();
        scheduleAppDetect(200);
    }

    /** Resolved settings for one app on the current headphone. null = SoundPulse off for it. */
    private static float[] resolveForApp(JSONObject prof, JSONObject rules, String pkg) {
        float bal = (float) prof.optDouble("balanceDb", 0.0);
        float boost = (float) prof.optDouble("boostDb", 0.0);
        JSONObject rule = (pkg != null && rules != null) ? rules.optJSONObject(pkg) : null;
        if (rule != null) {
            if (!rule.optBoolean("enabled", true)) return null;
            if ("custom".equals(rule.optString("mode", "follow"))) {
                bal = (float) rule.optDouble("balanceDb", 0.0);
                boost = (float) rule.optDouble("boostDb", 0.0);
            }
        }
        return new float[]{bal, boost};
    }

    private void refreshNotification() {
        if (!isHeadphoneConnected) {
            startForegroundWithNotif("Waiting for headphones…");
            return;
        }
        JSONObject prof = loadProfile(this, currentDeviceKey);
        if (!prof.optBoolean("enabled", true)) {
            startForegroundWithNotif(currentDeviceName + " · Paused");
            return;
        }
        String np = nowPlayingPkg;
        float[] v = resolveForApp(prof, loadAppRules(this, currentDeviceKey), np);
        String head = currentDeviceName + (np != null ? " · " + appLabel(np) : "");
        if (v == null) {
            startForegroundWithNotif(head + " · Off for this app");
            return;
        }
        String balStr = Math.abs(v[0]) < 0.05f ? "Center" : String.format(java.util.Locale.US, "%+.1f dB", v[0]);
        startForegroundWithNotif(String.format(
            java.util.Locale.US, "%s · Bal %s · Boost +%d dB", head, balStr, Math.round(v[1])
        ));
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
            .setOnlyAlertOnce(true)
            .build();

        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(101, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(101, notif);
        }
    }

    private void applyEffectsToAllSessions() {
        lastError = "";
        if (!isHeadphoneConnected) {
            releaseAllEffects();
            return;
        }
        JSONObject prof = loadProfile(this, currentDeviceKey);
        if (!prof.optBoolean("enabled", true)) {
            releaseAllEffects();
            return;
        }
        boolean limiterOn = prof.optBoolean("limiter", true);
        JSONObject rules = loadAppRules(this, currentDeviceKey);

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

            // Settings for the app that owns this session (session 0 = detected video app).
            float[] v = resolveForApp(prof, rules, sid == 0 ? videoAppPkg : se.pkg);
            float bal = v == null ? 0f : Math.max(-10.0f, Math.min(10.0f, v[0]));
            float boost = v == null ? 0f : v[1];
            boolean needBalance = Math.abs(bal) >= 0.05f;
            boolean needBoost = boost > 0.05f;

            // Targets. At Center + 0 dB boost (or app switched off) the ramp fades to 0 and
            // then releases the effects, so native sound / Dolby / OReality is untouched.
            // Constant-loudness symmetric pan (-10.0 to +10.0 dB => -5.0 to +5.0 dB per ear).
            se.needDp = needBalance;
            se.tgtLeftDb = needBalance ? -bal / 2.0f : 0f;
            se.tgtRightDb = needBalance ? bal / 2.0f : 0f;
            se.tgtMb = needBoost ? Math.max(0, Math.min(2000, Math.round(boost * 100f))) : 0;
            // Limiter only enabled when boosting volume (> 0 dB) so normal dynamics/bass are never squashed.
            se.limiter = needBoost && limiterOn;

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
                    if (se.limiterEnabled == null || se.limiterEnabled != se.limiter) {
                        se.dp.setLimiterAllChannelsTo(new DynamicsProcessing.Limiter(
                            true, se.limiter, 0, 1.0f, 60.0f, 4.0f, -0.5f, 0.0f
                        ));
                        se.limiterEnabled = se.limiter;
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

    private boolean hasAnnouncedSession() {
        for (Integer sid : sessionMap.keySet()) {
            if (sid != null && sid > 0) return true;
        }
        return false;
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
        mainHandler.removeCallbacks(appDetectTask);
        stopMediaListener();
        nowPlayingPkg = null;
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
