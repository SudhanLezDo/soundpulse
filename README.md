# SoundPulse

Per-headphone Android **Channel Balance**, **Left/Right Speech Clarity EQ**, and **Volume Booster** with a Material 3 Expressive UI.

## Features
- **Per-Device Headphone Profiles:** Saves separate settings for each wired, USB, or Bluetooth headphone (`AudioDeviceCallback`). Phone speaker is never modified.
- **Guided 2-Step Center-Lock Calibration:** Simultaneous stereo voice-center test + high-frequency speech clarity check.
- **Left & Right Speech Clarity EQ:** Independent `1–4.5 kHz` `DynamicsProcessing` `PostEq` sliders for crisp vocals.
- **Volume Booster & Safe Peak Limiter:** Up to `+15 dB` via `LoudnessEnhancer` with hardware peak limiting.
- **Frosted Floating Navigation:** Bottom bar and power button use the shared Pulse frosted-glass look (live 24px blur, light tint, hairline rim — same as PulseBrowser).
- **Quick Settings Tile & Auto-Apply:** Toggle from Android Quick Settings and auto-apply when headphones connect.

## Build APK
```bash
./build-apk.sh
```
Requires JDK 17+ and Android SDK (`platforms/android-36`, `build-tools/36.1.0`).
