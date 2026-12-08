package com.soundpulse.app;

import android.content.Intent;
import android.service.notification.NotificationListenerService;

/**
 * Exists only so the user can grant Notification access. With it, SoundPulse can read
 * which app owns the playing media session (VLC, YouTube, Netflix…) to apply that app's
 * settings. Notification contents are never read.
 */
public class MediaListenerService extends NotificationListenerService {
    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        // Access was just granted (or the listener restarted): let the engine pick it up.
        if (AudioEngineService.isRunning) {
            try {
                Intent svc = new Intent(this, AudioEngineService.class);
                svc.setAction(AudioEngineService.ACTION_APPLY);
                startForegroundService(svc);
            } catch (Throwable ignored) {}
        }
    }
}
