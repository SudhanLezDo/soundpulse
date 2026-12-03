package com.soundpulse.app;

import android.content.Intent;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import org.json.JSONObject;

public class SoundPulseTileService extends TileService {
    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(this);
        if (!snap.isHeadphone) {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivityAndCollapse(open);
            return;
        }
        JSONObject prof = AudioEngineService.loadProfile(this, snap.key);
        boolean nextEnabled = !prof.optBoolean("enabled", true);
        AudioEngineService.saveProfile(
            this,
            snap.key,
            snap.name,
            nextEnabled,
            (float) prof.optDouble("leftDb", 0.0),
            (float) prof.optDouble("rightDb", 0.0),
            (float) prof.optDouble("boostDb", 0.0),
            (float) prof.optDouble("leftClarityDb", 0.0),
            (float) prof.optDouble("rightClarityDb", 0.0),
            prof.optBoolean("limiter", true),
            prof.optString("preset", "")
        );
        Intent svc = new Intent(this, AudioEngineService.class);
        svc.setAction(AudioEngineService.ACTION_APPLY);
        startForegroundService(svc);
        updateTile();
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        AudioEngineService.DeviceInfoSnapshot snap = AudioEngineService.detectActiveOutput(this);
        if (!snap.isHeadphone) {
            tile.setState(Tile.STATE_INACTIVE);
            tile.setLabel("SoundPulse");
            tile.setSubtitle("No headphones");
        } else {
            JSONObject prof = AudioEngineService.loadProfile(this, snap.key);
            boolean enabled = prof.optBoolean("enabled", true);
            tile.setState(enabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
            tile.setLabel("SoundPulse");
            tile.setSubtitle(enabled ? snap.name : snap.name + " (Off)");
        }
        tile.updateTile();
    }
}
