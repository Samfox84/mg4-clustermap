package com.samfox84.clustermap;

import android.app.Presentation;
import android.content.Context;
import android.os.Bundle;
import android.view.Display;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * Full-screen map on the instrument cluster. Loads the Calm Launcher vector map page (map-vector.html,
 * protomaps-leaflet, flavor 'dark') from the local TileServer URL, or the raster fallback. Android pushes
 * GPS to it via window.setPos. Same look as the launcher's swipe-left map.
 */
public class ClusterPresentation extends Presentation {
    private final String url;
    private WebView web;
    volatile boolean pageReady;
    Runnable onReady;

    public ClusterPresentation(Context outer, Display clusterDisplay, String url) {
        super(outer, clusterDisplay);
        this.url = url;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(getContext());
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        web.setBackgroundColor(0xFF0E1114);
        web.setWebViewClient(new android.webkit.WebViewClient());
        web.addJavascriptInterface(new Bridge(), "AndroidMap");
        web.loadUrl(url);
        setContentView(web);
    }

    /** Push a GPS fix to the map page (lat, lon, speed m/s, bearing deg; -1 if unknown). */
    public void setPos(double lat, double lon, float spd, float brg) {
        if (web == null) return;
        final String js = "window.setPos&&window.setPos(" + lat + "," + lon + "," + spd + "," + brg + ");";
        web.post(new Runnable() { public void run() { try { web.evaluateJavascript(js, null); } catch (Throwable ignored) {} } });
    }

    final class Bridge {
        @JavascriptInterface
        public void status(String s) {
            if ("page-ready".equals(s)) {
                pageReady = true;
                final Runnable r = onReady;
                if (r != null && web != null) web.post(r);
            }
        }
    }
}
