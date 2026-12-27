package com.samfox84.clustermap;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Date;

/**
 * Background service: finds the instrument cluster (a 1920x720 secondary presentation display) and shows
 * the Calm-Launcher-style dark vector map on it, fed by the car's own GPS. If an offline map file
 * (calm-map.pmtiles in /CalmMap, Download/, or app files) is present it serves it locally and draws the
 * offline vector map; otherwise it falls back to the online raster page. Nothing is drawn on the centre screen.
 *
 * Writes a plain-text diagnostic to /sdcard/Download/clustermap-status.txt on every attempt (every display
 * it can see, which one it chose, the map file, and whether show() succeeded) so a blank cluster can be
 * diagnosed from the car's own file browser, with no laptop or adb.
 *
 * OTA: re-checks GitHub for a newer build every 15 minutes (not just once at launch), so an update is
 * picked up whenever the car finally reaches WiFi.
 */
public class ClusterService extends Service {
    private static final String TAG = "ClusterMap";
    private static final String CH = "clustermap";
    private static final long OTA_INTERVAL_MS = 15 * 60 * 1000L;

    private DisplayManager dm;
    private LocationManager lm;
    private TileServer server;
    private ClusterPresentation presentation;
    private double lastLat, lastLon; private float lastSpd = -1, lastBrg = -1; private boolean haveFix;

    private final Handler ota = new Handler(Looper.getMainLooper());
    private final Runnable otaTick = new Runnable() {
        public void run() {
            new Thread(new Updater(ClusterService.this), "ota").start();
            ota.postDelayed(this, OTA_INTERVAL_MS);   // keep checking so WiFi-joined-late still updates
        }
    };

    private int lastClusterId = -1;
    private final Handler hb = new Handler(Looper.getMainLooper());
    private final Runnable hbTick = new Runnable() {
        public void run() {
            try {
                boolean showing = presentation != null && presentation.isShowing();
                boolean ready = presentation != null && presentation.pageReady;
                String st = presentation != null ? presentation.lastStatus() : "-";
                RemoteLog.post("hb pres=" + showing + " disp=" + lastClusterId + " ready=" + ready + " fix=" + haveFix + " st=" + st);
            } catch (Throwable ignored) {}
            hb.postDelayed(this, 10000L);   // live heartbeat every 10s
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, buildNotification());
        dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);
        ensurePermission("android.permission.ACCESS_FINE_LOCATION");
        ensurePermission("android.permission.READ_EXTERNAL_STORAGE");
        ensurePermission("android.permission.WRITE_EXTERNAL_STORAGE");
        ensureOverlayAppOp();
        dm.registerDisplayListener(displayListener, null);
        startLocation();
        addAnchor();            // boot the process renderer so the cluster WebView can run
        showOnCluster();
        ota.post(otaTick);                            // first check now, then every 15 min
        hb.post(hbTick);                              // live diagnostics heartbeat
    }

    /**
     * Pick the instrument cluster from all displays. The cluster is a non-default presentation display,
     * 1920x720 on this head unit. Scores candidates and records everything to the report for diagnosis.
     */
    private Display findCluster(StringBuilder report) {
        Display chosen = null; int best = Integer.MIN_VALUE;
        try {
            for (Display d : dm.getDisplays()) {
                Point sz = new Point();
                try { d.getRealSize(sz); } catch (Throwable ignored) {}
                int id = d.getDisplayId(), fl = d.getFlags();
                boolean pres = (fl & Display.FLAG_PRESENTATION) != 0;
                report.append("  id=").append(id).append(" name='").append(d.getName()).append("' ")
                      .append(sz.x).append("x").append(sz.y)
                      .append(" flags=0x").append(Integer.toHexString(fl))
                      .append(pres ? " [PRESENTATION]" : "").append("\n");
                Log.i(TAG, "display id=" + id + " name=" + d.getName() + " " + sz.x + "x" + sz.y + " flags=0x" + Integer.toHexString(fl));

                if (id == Display.DEFAULT_DISPLAY) continue;
                boolean is1920 = (sz.x == 1920 && sz.y == 720);
                if (!pres && !is1920) continue;        // don't grab a random non-cluster panel
                int score = (pres ? 2 : 0) + (is1920 ? 4 : (sz.x > sz.y ? 1 : 0));
                if (score > best) { best = score; chosen = d; }
            }
        } catch (Throwable t) { report.append("  findCluster error: ").append(t).append("\n"); }
        report.append("chosen: ").append(chosen == null ? "NONE" : ("id=" + chosen.getDisplayId())).append("\n");
        return chosen;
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

        StringBuilder rep = new StringBuilder();
        rep.append("Cluster Map status @ ").append(new Date()).append("\n");
        try { rep.append("version ").append(getPackageManager().getPackageInfo(getPackageName(), 0).versionName).append("\n"); } catch (Throwable ignored) {}
        rep.append("--- displays ---\n");
        Display cluster = findCluster(rep);

        String url, boot;
        File map = findMapFile();
        rep.append("--- map ---\n");
        if (map != null) {
            try {
                if (server != null) server.stop();
                int port = (server = new TileServer(map, getAssets())).start();
                url = "http://127.0.0.1:" + port + "/map-vector.html?ax=0.5&ay=0.5";
                boot = "map: " + map.getName() + " " + (map.length() / (1024 * 1024)) + "MB :" + port;
                rep.append("file: ").append(map.getAbsolutePath()).append(" (").append(map.length() / (1024 * 1024)).append(" MB)\n");
                rep.append("server port: ").append(port).append("\n");
            } catch (Throwable e) {
                Log.w(TAG, "tileserver failed, raster fallback", e);
                url = "file:///android_asset/map/index.html";
                boot = "map: server failed — online fallback";
                rep.append("tileserver FAILED: ").append(e).append(" — online raster fallback\n");
            }
        } else {
            url = "file:///android_asset/map/index.html";
            boot = "map: none in Download — online fallback";
            rep.append("no .pmtiles in /CalmMap, /Download or app files — online raster fallback\n");
        }
        rep.append("url: ").append(url).append("\n");

        if (cluster == null) {
            rep.append("RESULT: no cluster display found — nothing shown\n");
            writeReport(rep.toString());
            Log.i(TAG, "no cluster display yet — waiting");
            return;
        }

        try {
            presentation = new ClusterPresentation(getApplicationContext(), cluster, url, boot);
            presentation.onReady = new Runnable() { public void run() { if (haveFix && presentation != null) presentation.setPos(lastLat, lastLon, lastSpd, lastBrg); } };
            presentation.show();
            lastClusterId = cluster.getDisplayId();
            rep.append("RESULT: Presentation.show() on display ").append(cluster.getDisplayId()).append(" OK\n");
            Log.i(TAG, "map shown on cluster display " + cluster.getDisplayId());
        } catch (Throwable t) {
            rep.append("RESULT: Presentation.show() THREW: ").append(t).append("\n");
            Log.w(TAG, "show failed", t);
            presentation = null;
        }
        writeReport(rep.toString());
    }

    /** Write the diagnostic to Download (openable in the car's file browser) and app files as a backup. */
    private void writeReport(String text) {
        RemoteLog.post(text);   // and ship it to the web so it can be read back without touching the car
        File[] outs = {
            new File(new File(Environment.getExternalStorageDirectory(), "Download"), "clustermap-status.txt"),
            new File(getExternalFilesDir(null), "clustermap-status.txt")
        };
        for (File f : outs) {
            try {
                File dir = f.getParentFile();
                if (dir != null && !dir.isDirectory()) dir.mkdirs();
                try (FileOutputStream fo = new FileOutputStream(f)) { fo.write(text.getBytes("UTF-8")); }
                Log.i(TAG, "wrote " + f.getAbsolutePath());
            } catch (Throwable t) { Log.w(TAG, "writeReport " + f, t); }
        }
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

    /**
     * A 1x1, transparent, NON-touchable, NON-focusable overlay window on the main display. It gives the
     * background process a real hardware-accelerated foreground window — which is what lets the WebView on
     * the cluster Presentation actually start its renderer. It never covers anything or catches a touch:
     * FLAG_NOT_TOUCHABLE lets every touch pass straight through to the apps underneath.
     */
    private WindowManager anchorWm;
    private View anchorView;

    private void addAnchor() {
        try {
            anchorWm = (WindowManager) getApplicationContext().getSystemService(WINDOW_SERVICE);
            anchorView = new View(getApplicationContext());
            int type = android.os.Build.VERSION.SDK_INT >= 26
                    ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    : WindowManager.LayoutParams.TYPE_SYSTEM_ALERT;
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(
                    1, 1, type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.TOP | Gravity.START;
            p.x = 0; p.y = 0;
            anchorWm.addView(anchorView, p);
            RemoteLog.post("anchor: 1x1 pass-through overlay added on main display");
        } catch (Throwable t) {
            RemoteLog.post("anchor: FAILED " + t);
        }
    }

    /** Allow the SYSTEM_ALERT_WINDOW app-op so TYPE_SYSTEM_ALERT is permitted (platform app). */
    private void ensureOverlayAppOp() {
        try {
            Object ops = getSystemService(APP_OPS_SERVICE);
            // OP_SYSTEM_ALERT_WINDOW = 24, MODE_ALLOWED = 0
            ops.getClass().getMethod("setMode", int.class, int.class, String.class, int.class)
               .invoke(ops, 24, Process.myUid(), getPackageName(), 0);
        } catch (Throwable ignored) {}
    }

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
        ota.removeCallbacks(otaTick);
        hb.removeCallbacks(hbTick);
        if (anchorWm != null && anchorView != null) { try { anchorWm.removeView(anchorView); } catch (Throwable ignored) {} }
        try { dm.unregisterDisplayListener(displayListener); } catch (Throwable ignored) {}
        try { lm.removeUpdates(locListener); } catch (Throwable ignored) {}
        if (presentation != null) { try { presentation.dismiss(); } catch (Throwable ignored) {} }
        if (server != null) { server.stop(); server = null; }
        super.onDestroy();
    }
}
