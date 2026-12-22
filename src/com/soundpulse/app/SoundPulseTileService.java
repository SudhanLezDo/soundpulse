package com.soundpulse.app;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import org.json.JSONObject;

/**
 * Quick Settings tile that works like a master switch:
 * active = the engine is running and SoundPulse is on for the connected headphones.
 */
public class SoundPulseTileService extends TileService {

    @Override
    public void onTileAdded() {
        super.onTileAdded();
        updateTile();
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        try {
            AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(this);
            boolean running = AudioEngineService.isEngineOn();

            if (!snap.isHeadphone) {
                // No headphones: start the engine so it is ready when they connect; if it already runs, open the app.
                if (running || !startEngine()) openApp();
                updateTile();
                return;
            }

            JSONObject prof = AudioEngineService.loadProfile(this, snap.key);
            boolean enabled = prof.optBoolean("enabled", true);
            boolean turnOn = !(running && enabled);

            AudioEngineService.saveProfile(
                this, snap.key, prof.optString("deviceName", snap.name), turnOn,
                (float) prof.optDouble("balanceDb", 0.0),
                (float) prof.optDouble("boostDb", 0.0),
                prof.optBoolean("limiter", true),
                prof.optString("preset", "")
            );

            // Engine already running: apply in place (no service start from the background).
            boolean applied = turnOn ? AudioEngineService.repairIfRunning() : AudioEngineService.reapplyIfRunning();
            if (!applied && turnOn && !startEngine()) {
                openApp();
            }
            notifyApp();
        } catch (Throwable t) {
            openApp();
        }
        updateTile();
    }

    private boolean startEngine() {
        try {
            Intent svc = new Intent(this, AudioEngineService.class);
            svc.setAction(AudioEngineService.ACTION_APPLY);
            AudioEngineService.startRequestedAt = System.currentTimeMillis();
            startForegroundService(svc);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Lets an open app window refresh its power button. */
    private void notifyApp() {
        Intent b = new Intent(AudioEngineService.ACTION_DEVICE_CHANGED);
        b.setPackage(getPackageName());
        sendBroadcast(b);
    }

    private void openApp() {
        Intent open = new Intent(this, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                PendingIntent pi = PendingIntent.getActivity(
                    this, 10, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(open);
            }
        } catch (Throwable ignored) {}
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_qs_tile));
        tile.setLabel("SoundPulse");

        AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(this);
        boolean running = AudioEngineService.isEngineOn();
        boolean active;
        String sub;
        if (!snap.isHeadphone) {
            active = running;
            sub = running ? "Waiting for headphones" : "Off";
        } else {
            JSONObject prof = AudioEngineService.loadProfile(this, snap.key);
            String name = prof.optString("deviceName", snap.name);
            active = running && prof.optBoolean("enabled", true);
            sub = active ? name : "Off";
        }
        tile.setState(active ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.setSubtitle(sub);
        if (Build.VERSION.SDK_INT >= 30) tile.setStateDescription(active ? "On" : "Off");
        tile.updateTile();
    }
}
