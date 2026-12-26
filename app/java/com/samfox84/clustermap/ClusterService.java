package com.samfox84.clustermap;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.UserHandle;
import android.util.Log;
import android.view.Display;

/**
 * Background service: finds the instrument cluster (a secondary Presentation display), shows the
 * full-screen map on it, and feeds it the car's own GPS. Nothing is drawn on the centre screen.
 * Survives the cluster appearing late (CarService boots after us) via a DisplayManager listener.
 */
public class ClusterService extends Service {
    private static final String TAG = "ClusterMap";
    private static final String CH = "clustermap";

    private DisplayManager dm;
    private LocationManager lm;
    private ClusterPresentation presentation;
    private double lastLat, lastLon; private boolean haveFix;

    @Override
    public void onCreate() {
        super.onCreate();
        startForeground(1, buildNotification());
        dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        lm = (LocationManager) getSystemService(LOCATION_SERVICE);

        dm.registerDisplayListener(displayListener, null);
        startLocation();
        showOnCluster();
    }

    /** Pick the cluster: the first Presentation-category display that isn't the main screen. */
    private Display findCluster() {
        try {
            for (Display d : dm.getDisplays()) {
                Log.i(TAG, "display id=" + d.getDisplayId() + " name=" + d.getName() + " flags=0x" + Integer.toHexString(d.getFlags()));
            }
            Display[] pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION);
            if (pres != null && pres.length > 0) return pres[0];
        } catch (Throwable t) { Log.w(TAG, "findCluster", t); }
        return null;
    }

    private void showOnCluster() {
        if (presentation != null && presentation.isShowing()) return;
        Display cluster = findCluster();
        if (cluster == null) { Log.i(TAG, "no cluster display yet — waiting"); return; }
        try {
            presentation = new ClusterPresentation(this, cluster);
            presentation.show();
            if (haveFix) presentation.setPos(lastLat, lastLon);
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
        ensurePermission("android.permission.ACCESS_FINE_LOCATION");
        try {
            for (String p : new String[]{ LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER }) {
                if (!lm.getAllProviders().contains(p)) continue;
                Location last = lm.getLastKnownLocation(p);
                if (last != null) onLoc(last);
                lm.requestLocationUpdates(p, 1000L, 0f, locListener);
            }
        } catch (Throwable t) { Log.w(TAG, "startLocation", t); }
    }

    private void onLoc(Location l) {
        lastLat = l.getLatitude(); lastLon = l.getLongitude(); haveFix = true;
        if (presentation != null) presentation.setPos(lastLat, lastLon);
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
        super.onDestroy();
    }
}
