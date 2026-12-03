package com.soundpulse.app;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

public class HeadphoneAutoReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        SharedPreferences prefs = context.getSharedPreferences(AudioEngineService.PREFS_NAME, Context.MODE_PRIVATE);
        if (!prefs.getBoolean("auto_apply_enabled", true)) return;

        String action = intent.getAction();
        boolean shouldCheck = false;
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)) {
            shouldCheck = AudioEngineService.detectActiveOutput(context).isHeadphone;
        } else if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
            int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
            shouldCheck = (state == BluetoothProfile.STATE_CONNECTED || state == BluetoothProfile.STATE_DISCONNECTED);
        } else if (Intent.ACTION_HEADSET_PLUG.equals(action)) {
            shouldCheck = true;
        }

        if (shouldCheck) {
            try {
                Intent svc = new Intent(context, AudioEngineService.class);
                svc.setAction(AudioEngineService.ACTION_APPLY);
                context.startForegroundService(svc);
            } catch (Throwable ignored) {}
        }
    }
}
