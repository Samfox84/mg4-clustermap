package com.samfox84.clustermap;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.IntentSender;
import android.content.pm.PackageInstaller;
import android.util.Log;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * OTA update from GitHub, Calm Launcher style: on launch (background thread) fetch releases/latest.json,
 * and if its version differs from the installed one, download the APK and install it silently via
 * PackageInstaller (allowed because the app is platform-signed with INSTALL_PACKAGES). Never blocks:
 * any failure is swallowed so the cluster map always keeps running on the current build.
 */
public final class Updater implements Runnable {
    private static final String TAG = "ClusterMap";
    private static final String REPO = "https://raw.githubusercontent.com/Samfox84/mg4-clustermap/main/";
    private static final String LATEST = REPO + "releases/latest.json";

    private final Context ctx;
    public Updater(Context c) { ctx = c; }

    @Override
    public void run() {
        try {
            JSONObject o = new JSONObject(get(LATEST));
            String remote = o.optString("version", "");
            String local = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
            if (remote.isEmpty() || remote.equals(local)) { Log.i(TAG, "OTA: up to date (" + local + ")"); return; }

            Log.i(TAG, "OTA: updating " + local + " -> " + remote);
            File apk = new File(ctx.getExternalCacheDir(), "update.apk");
            download(REPO + o.getString("apk"), apk);
            install(apk);
        } catch (Throwable t) { Log.w(TAG, "OTA failed", t); }
    }

    private void install(File apk) throws Exception {
        PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        int id = pi.createSession(params);
        PackageInstaller.Session session = pi.openSession(id);
        try (OutputStream out = session.openWrite("cluster", 0, apk.length());
             InputStream in = new FileInputStream(apk)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            session.fsync(out);
        }
        // After install, bounce through the invisible launcher activity so the new code restarts the service.
        Intent i = new Intent(ctx, MainActivity.class);
        PendingIntent pending = PendingIntent.getActivity(ctx, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        IntentSender sender = pending.getIntentSender();
        session.commit(sender);
    }

    private String get(String u) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(4000); c.setReadTimeout(4000);
        StringBuilder s = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
            String l; while ((l = r.readLine()) != null) s.append(l);
        }
        return s.toString();
    }

    private void download(String u, File out) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
        c.setConnectTimeout(5000); c.setReadTimeout(30000);
        try (InputStream in = c.getInputStream(); FileOutputStream fo = new FileOutputStream(out)) {
            byte[] buf = new byte[65536]; int n;
            while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
        }
    }
}
