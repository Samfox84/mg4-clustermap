package com.samfox84.clustermap;

import android.util.Log;

import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Posts diagnostics to a public ntfy.sh topic so they can be read back over the web without the user
 * touching the car. No location/GPS is ever sent — only display info, the map file decision, the show
 * result and WebView render events. Fire-and-forget; any failure is swallowed.
 *
 * Read back with:  https://ntfy.sh/mg4clustermap-samfox84-diag/json?poll=1
 */
public final class RemoteLog {
    private static final String TOPIC = "https://ntfy.sh/mg4clustermap-samfox84-diag";

    private RemoteLog() {}

    public static void post(final String line) {
        new Thread(new Runnable() {
            public void run() {
                HttpURLConnection c = null;
                try {
                    c = (HttpURLConnection) new URL(TOPIC).openConnection();
                    c.setConnectTimeout(5000);
                    c.setReadTimeout(5000);
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    byte[] b = line.getBytes("UTF-8");
                    OutputStream o = c.getOutputStream();
                    o.write(b);
                    o.close();
                    c.getResponseCode();
                } catch (Throwable t) {
                    Log.w("ClusterMap", "remotelog: " + t);
                } finally {
                    if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
                }
            }
        }, "remotelog").start();
    }
}
