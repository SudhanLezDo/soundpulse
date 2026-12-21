package com.soundpulse.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import org.json.JSONObject;

import java.security.MessageDigest;

/**
 * Lets Pulse Player show and change the balance of the connected headphones, so the user has one value for both apps.
 * Only Pulse Player can use it: the caller's package name and signing certificate are checked on every call.
 * "get" returns the state, "set" changes balanceDb and/or boostDb (0 to 20) and nothing else. Changes are announced on {@link #STATE}.
 */
public class LinkProvider extends ContentProvider {
    public static final Uri STATE = Uri.parse("content://com.soundpulse.app.link/state");
    private static final String FRIEND = "com.pulseplayer.app";
    private static final String FRIEND_CERT = "a1a8788cd0c5e3e26bd72fd5c275586a0e5b19acb7d957e2c1f9eee3b686090c";

    /** Call after every change of device, profile or on/off. */
    static void announce(Context ctx) {
        try { ctx.getContentResolver().notifyChange(STATE, null); } catch (Throwable ignored) {}
    }

    private boolean isFriend() {
        Context ctx = getContext();
        if (ctx == null) return false;
        PackageManager pm = ctx.getPackageManager();
        String[] names = pm.getPackagesForUid(Binder.getCallingUid());
        if (names == null || names.length != 1 || !FRIEND.equals(names[0])) return false;
        byte[] cert = new byte[FRIEND_CERT.length() / 2];
        for (int i = 0; i < cert.length; i++) cert[i] = (byte) Integer.parseInt(FRIEND_CERT.substring(i * 2, i * 2 + 2), 16);
        return pm.hasSigningCertificate(FRIEND, cert, PackageManager.CERT_INPUT_SHA256);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        if (!isFriend()) throw new SecurityException("not allowed");
        Context ctx = getContext();
        long id = Binder.clearCallingIdentity();
        try {
            AudioEngineService.DeviceInfoSnapshot out = AudioEngineService.detectActiveOutput(ctx);
            JSONObject prof = AudioEngineService.loadProfile(ctx, out.key);
            boolean working = AudioEngineService.isRunning && out.isHeadphone && prof.optBoolean("enabled", true);
            if ("set".equals(method) && working && extras != null && (extras.containsKey("balanceDb") || extras.containsKey("boostDb"))) {
                float db = extras.containsKey("balanceDb") ? extras.getFloat("balanceDb") : (float) prof.optDouble("balanceDb", 0.0);
                float boost = extras.containsKey("boostDb") ? extras.getFloat("boostDb") : (float) prof.optDouble("boostDb", 0.0);
                if (!Float.isNaN(db) && !Float.isNaN(boost)) {
                    db = Math.max(-10f, Math.min(10f, db));
                    boost = Math.max(0f, Math.min(20f, boost));
                    AudioEngineService.saveProfile(ctx, out.key, prof.optString("deviceName", out.name), true, db,
                        boost, prof.optBoolean("limiter", true), prof.optString("preset", ""));
                    prof = AudioEngineService.loadProfile(ctx, out.key);
                    AudioEngineService.reapplyIfRunning();
                }
            }
            Bundle b = new Bundle();
            b.putBoolean("working", working);
            b.putBoolean("headphone", out.isHeadphone);
            b.putString("deviceKey", out.key);
            b.putString("deviceName", prof.optString("deviceName", out.name));
            b.putFloat("balanceDb", (float) prof.optDouble("balanceDb", 0.0));
            b.putFloat("boostDb", (float) prof.optDouble("boostDb", 0.0));
            b.putBoolean("canBoost", true);
            return b;
        } finally {
            Binder.restoreCallingIdentity(id);
        }
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { return null; }
    @Override public int delete(Uri u, String s, String[] a) { return 0; }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { return 0; }
}
