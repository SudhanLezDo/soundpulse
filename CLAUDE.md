# SoundPulse — Project Context & Changelog

## Overview
- **Package:** `com.soundpulse.app`
- **Current Version:** `v1.2.33` (build `36`)
- **OTA Endpoint:** `https://soundpulse-updates.vercel.app`
- **GitHub Repo:** `SudhanLezDo/soundpulse`
- **Purpose:** Headphone-only Android channel balance (`-10.0` to `+10.0 dB` in `0.1 dB` steps) and volume booster (`0` to `+15 dB` + hardware peak limiter) with per-headphone profiles and M3 Expressive UI.

## Key Files
- `AndroidManifest.xml` — Permissions (`MODIFY_AUDIO_SETTINGS`, `VIBRATE`, `BLUETOOTH_CONNECT`, `REQUEST_INSTALL_PACKAGES`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `QUERY_ALL_PACKAGES`), `AudioEngineService`, `MediaListenerService`, `SoundPulseTileService`, `HeadphoneAutoReceiver`, `ApkFileProvider`.
- `src/com/soundpulse/app/AudioEngineService.java` — Foreground service managing headphone detection, per-headphone JSON profiles, and Auto-Switch `DynamicsProcessing`:
  - **Music Mode** (apps broadcasting `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION`, e.g., Bitcode, Spotify, YouTube Music): `VARIANT_FAVOR_FREQUENCY_RESOLUTION`, `priority = 0` so Dolby Atmos stays ON.
  - **Video / OTT Mode** (`CONTENT_TYPE_MOVIE` or playback starting without session broadcast, e.g., VLC, mpv, OTT): `VARIANT_FAVOR_TIME_RESOLUTION`, `priority = Integer.MAX_VALUE` on `sessionId = 0`.
- `src/com/soundpulse/app/MainActivity.java` — WebView host, Material You Dynamic Color, live hardware volume sync (`VOLUME_CHANGED_ACTION`), gentle `Vibrator` haptics, OTA downloader.
- `assets/www/index.html`, `styles.css`, `app.js` — 3-tab M3E UI (`Menu`, `Apps`, `Settings`), thumb-grab-only sliders (`bindThumbOnlySlider`), vertical overscroll bounce, bottom & top progressive blur, 3-option theme (`System`, `Light`, `Dark`) + separate `Pure AMOLED` toggle, separate `Slider Haptics` (ON) and `Navigation & Tap Haptics` (OFF), Saved Profiles with Delete confirmation sheet.

## Build & Deploy
- Signing: `soundpulse-signing.p12` (chmod 600, git-ignored via `*.p12`) + macOS Keychain item "SoundPulse signing key"; `build-apk.sh` reads it with `security find-generic-password` (or `KS_PASS`) and passes it via the environment; the build fails instead of generating a new key. Backup: `~/Documents/Pulse Apps Signing Key Backup/` (certificate SHA-256 ecea2647…ae5c2f, unchanged).
- Verify JS: `node --check assets/www/app.js`
- Build & Deploy OTA: `./release.sh "<release notes>"`
- Note: On this Mac, `git` / `python3` trigger `xcode-select`; use `/Users/apple/.local/bin/gh` and `node` / `ruby`.

## Rules & Constraints
- Floating nav = PulseBrowser frosted-bar recipe (see Recent Changes v1.2.31); keep it consistent across the Pulse apps.
- Headphones only (phone speaker bypassed).
- Zero EQ / MBC / PostEQ bands in `DynamicsProcessing` (pure gain only; Peak Limiter only when `boostDb > 0`).
- Horizontal swipe-to-switch-tabs is disabled; click-only bottom nav bar.
- All sliders use thumb-grab-only (`pointer-events: none` on track) to prevent accidental touches.

## Recent Changes
- **v1.2.33 (build 36):** Apps tab. Per-headphone app rules in prefs `apps_<deviceKey>` (`enabled`, `mode` follow|custom, `balanceDb`, `boostDb`). Apps not in the list, or set to Follow, use the headphone profile; Custom replaces it; Off bypasses SoundPulse. Music apps are identified by the `EXTRA_PACKAGE_NAME` in the effect-session broadcast; video apps (session 0) via `MediaSessionManager` when Notification access is granted (`MediaListenerService`, empty `NotificationListenerService`). Add apps manually (search sheet), remove with Undo snackbar. Pre-feature backup: `../soundpulse-backup-v1.2.32/`.
- **v1.2.32 (build 35):** Wavelet-style engine in `AudioEngineService`: effects attach once per session and only parameters change (no disable/re-enable or rebuild during playback → no cracks on track change/seek). All gain changes ramp (0.5 dB / 1 dB per 20 ms) so effects fade in. Session 0 is used only in Video mode (no double boost on music apps); video mode is debounced 1.5 s and ignores the 0-player gap during track changes. DP limiter stage always present, enabled only while boosting.
- **v1.2.31 (build 34):** Bottom navigation bar and the power button (when off) use the PulseBrowser frosted-bar recipe: `color-mix(--surface-high 52% dark / 58% light, transparent)`, `backdrop-filter: blur(24px) saturate(170%)`, 0.7px hairline rim (`--frost-rim`), no drop shadow (`styles.css`, end of file: `.bottom-nav`, `.frost-btn`, `.nav-power-btn:not(.active)`).
- **v1.2.30 (build 33):** Single centered column tablet layout (`max-width: 620px`, Channel Balance on top, Volume Booster below).
- **v1.2.29 (build 32):** Xiaomi Video Mode now uses `VARIANT_FAVOR_FREQUENCY_RESOLUTION` + `Integer.MAX_VALUE` priority so channel balance applies cleanly without muffling (Oppo untouched).
- **v1.2.28 (build 31):** Tablet 2-column grid layout (`>= 720px`), deduplicated Bluetooth headphone profiles across A2DP/BLE address changes, and Xiaomi/MIUI-safe Video Mode (`VARIANT_FAVOR_FREQUENCY_RESOLUTION` on Xiaomi while keeping Oppo untouched).
- **v1.2.27 (build 30):** Removed Shizuku/ADB dependencies; restored pure standalone Wavelet-style Auto-Switch (`DynamicsProcessing`).
- **v1.2.23 (build 26):** Full-width M3E `Cancel` / `Delete` buttons in Saved Profile confirmation popup.
- **v1.2.22 (build 25):** Auto-Switch DSP mode (Bitcode/Music vs VLC/mpv/Video) and removed non-working profile edit button.
- **v1.2.20 (build 23):** Disabled horizontal swipe/spring, removed Volume Boost preset chips.
- **v1.2.18 (build 21):** Header-style top progressive blur, `Vibrator` micro-haptics, thumb-grab-only sliders.
