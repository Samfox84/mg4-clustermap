package com.samfox84.clustermap;

import android.app.Presentation;
import android.content.Context;
import android.os.Bundle;
import android.view.Display;
import android.view.WindowManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

/**
 * A full-screen WebView map shown on the instrument cluster (a secondary Presentation display).
 * The page lives in app/assets/map/index.html; Android feeds it GPS via setPos(lat,lon).
 */
public class ClusterPresentation extends Presentation {
    private WebView web;

    public ClusterPresentation(Context outer, Display clusterDisplay) {
        super(outer, clusterDisplay);
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setType(WindowManager.LayoutParams.TYPE_PRESENTATION);
        web = new WebView(getContext());
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        web.setBackgroundColor(0xFF0E1114);
        web.loadUrl("file:///android_asset/map/index.html");
        setContentView(web);
    }

    /** Push a new location to the map. Safe to call before the page finishes loading. */
    public void setPos(final double lat, final double lon) {
        if (web == null) return;
        final String js = "window.setPos && window.setPos(" + lat + "," + lon + ");";
        web.post(new Runnable() {
            public void run() { try { web.evaluateJavascript(js, null); } catch (Throwable ignored) {} }
        });
    }
}
