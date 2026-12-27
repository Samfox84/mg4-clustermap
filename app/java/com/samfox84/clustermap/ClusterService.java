package com.samfox84.clustermap;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.IBinder;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;
import android.view.Display;

import java.io.File;

/**
 * Background service: finds the instrument cluster (a secondary Presentation display) and shows the
 * Calm-Launcher-style dark vector map on it, fed by the car's own GPS. If an offline map file
 * (calm-map.pmtiles in /CalmMap, Download/, or app files) is present it serves it locally and draws the
 * offline vector map; otherwise it falls back to the online raster page. Nothing is drawn on the centre screen.
 */
public class ClusterService extends Service {
    private static final String TAG = "ClusterMap";
    private static final String CH = "clustermap";

    private DisplayManager dm;
    private LocationManager lm;
    private TileServer server;
    private ClusterPresentation presentation;
    private double lastLat, lastLon; private float lastSpd = -1, lastBrg = -1; private boolean haveFix;

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, buildNotification());
        dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        ensurePermission("android.permission.ACCESS_FINE_LOCATION");
        ensurePermission("android.permission.READ_EXTERNAL_STORAGE");
        dm.registerDisplayListener(displayListener, null);
        startLocation();
        showOnCluster();
        new Thread(new Updater(this), "ota").start();   // silent OTA from GitHub, never blocks the map
    }

    private Display findCluster() {
        try {
            for (Display d : dm.getDisplays())
                Log.i(TAG, "display id=" + d.getDisplayId() + " name=" + d.getName() + " flags=0x" + Integer.toHexString(d.getFlags()));
            Display[] pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
            if (pres != null && pres.length > 0) return pres[0];
        } catch (Throwable t) { Log.w(TAG, "findCluster", t); }
        return null;
    }

    /** calm-map.pmtiles (or any .pmtiles) in /CalmMap, Download/, or the app's external files dir. */
    private File findMapFile() {
        try {
            File ext = Environment.getExternalStorageDirectory();
            File[] cands = { new File(ext, "CalmMap"), new File(ext, "Download"), getExternalFilesDir(null) };
            for (File dir : cands) {
                if (dir == null || !dir.isDirectory()) continue;
                File named = new File(dir, "calm-map.pmtiles");
                if (named.isFile() && named.length() > 1024) return named;
                File[] fs = dir.listFiles();
                if (fs != null) for (File f : fs)
                    if (f.isFile() && f.getName().toLowerCase().endsWith(".pmtiles") && f.length() > 1024) return f;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private void showOnCluster() {
        if (presentation != null && presentation.isShowing()) return;
        Display cluster = findCluster();
        if (cluster == null) { Log.i(TAG, "no cluster display yet — waiting"); return; }

        String url, boot;
        File map = findMapFile();
        if (map != null) {
            try {
                if (server != null) server.stop();
                int port = (server = new TileServer(map, getAssets())).start();
                url = "http://127.0.0.1:" + port + "/map-vector.html?ax=0.5&ay=0.5";
                boot = "map: " + map.getName() + " " + (map.length() / (1024 * 1024)) + "MB :" + port;
                Log.i(TAG, "offline map: " + map.getName() + " (" + (map.length() / (1024 * 1024)) + " MB) on port " + port);
            } catch (Throwable e) {
                Log.w(TAG, "tileserver failed, raster fallback", e);
                url = "file:///android_asset/map/index.html";
                boot = "map: server failed — online fallback";
            }
        } else {
            Log.i(TAG, "no .pmtiles found — online raster fallback (put calm-map.pmtiles in /sdcard/Download)");
            url = "file:///android_asset/map/index.html";
            boot = "map: none in Download — online fallback";
        }

        try {
            presentation = new ClusterPresentation(this, cluster, url, boot);
            presentation.onReady = new Runnable() { public void run() { if (haveFix && presentation != null) presentation.setPos(lastLat, lastLon, lastSpd, lastBrg); } };
            presentation.show();
            Log.i(TAG, "map shown on cluster display " + cluster.getDisplayId());
        } catch (Throwable t) { Log.w(TAG, "show failed", t); presentation = null; }
    }

    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        public void onDisplayAdded(int id) { showOnCluster(); }
        public void onDisplayRemoved(int id) {
            if (presentation != null) { try { presentation.dismiss(); } catch (Throwable ignored) {} presentation = null; }
        }
        public void onDisplayChanged(int id) {}
    };

    private void startLocation() {
        try {
            for (String p : new String[]{ LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER }) {
                if (!lm.getAllProviders().contains(p)) continue;
                Location last = lm.getLastKnownLocation(p);
                if (last != null) onLoc(last);
                lm.requestLocationUpdates(p, 1000L, 0f, locListener);
            }
        } catch (Throwable t) { Log.w(TAG, "startLocation", t); }
    }

    private void onLoc(Location l) {
        lastLat = l.getLatitude(); lastLon = l.getLongitude();
        lastSpd = l.hasSpeed() ? l.getSpeed() : -1f;
        lastBrg = l.hasBearing() ? l.getBearing() : -1f;
        haveFix = true;
        if (presentation != null && presentation.pageReady) presentation.setPos(lastLat, lastLon, lastSpd, lastBrg);
    }

    private final LocationListener locListener = new LocationListener() {
        public void onLocationChanged(Location l) { onLoc(l); }
        public void onProviderEnabled(String p) {}
        public void onProviderDisabled(String p) {}
        public void onStatusChanged(String p, int s, Bundle e) {}
    };

    private void ensurePermission(String perm) {
        try {
            if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) return;
            PackageManager pm = getPackageManager();
            pm.getClass().getMethod("grantRuntimePermission", String.class, String.class, UserHandle.class)
                    .invoke(pm, getPackageName(), perm, Process.myUserHandle());
        } catch (Throwable ignored) {}
    }

    private Notification buildNotification() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH, "Cluster map", NotificationManager.IMPORTANCE_MIN));
        return new Notification.Builder(this, CH)
                .setContentTitle("Cluster map running")
                .setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .build();
    }

    @Override public int onStartCommand(Intent i, int flags, int startId) { showOnCluster(); return START_STICKY; }
    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onDestroy() {
        try { dm.unregisterDisplayListener(displayListener); } catch (Throwable ignored) {}
        try { lm.removeUpdates(locListener); } catch (Throwable ignored) {}
        if (presentation != null) { try { presentation.dismiss(); } catch (Throwable ignored) {} }
        if (server != null) { server.stop(); server = null; }
        super.onDestroy();
    }
}
