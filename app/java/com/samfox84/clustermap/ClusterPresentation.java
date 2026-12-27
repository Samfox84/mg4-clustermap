package com.samfox84.clustermap;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * Full-screen map on the instrument cluster. Loads the Calm Launcher vector map page (map-vector.html,
 * protomaps-leaflet, flavor 'dark') from the local TileServer URL, or the raster fallback. Android pushes
 * GPS to it via window.setPos. Same look as the launcher's swipe-left map.
 *
 * Two robustness fixes over the first build:
 *  - After the page is ready it fires a window 'resize' event a few times. In a Presentation window the
 *    WebView can come up before it knows its size, so Leaflet initialises at 0x0 and draws nothing (black
 *    screen). The resize event makes the page call map.invalidateSize() and the tiles appear.
 *  - A small status line in the top-left reports the map file, the live size/tile count the page emits at
 *    ~2.8s, and any engine error, so a blank cluster explains itself. It fades out once tiles are drawing.
 */
public class ClusterPresentation extends Presentation {
    private static final String TAG = "ClusterMap";

    private final String url;
    private final String boot;   // one-line summary of the map file / server, shown first
    private WebView web;
    private TextView status;
    private String lastStatus = "";
    volatile boolean pageReady;
    Runnable onReady;

    public ClusterPresentation(Context outer, Display clusterDisplay, String url, String boot) {
        super(outer, clusterDisplay);
        this.url = url;
        this.boot = boot;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);

        // Shown from a background service (non-Activity context), the default Presentation window
        // type renders nothing on the MG4 cluster — total black. The Calm Launcher's proven cluster
        // code solves this with a system window type; this app is platform-signed so it can too.
        setTitle("Cluster map");
        setCancelable(false);
        Window w = getWindow();
        if (w != null) {
            try { w.setType(WindowManager.LayoutParams.TYPE_SYSTEM_ALERT); } catch (Throwable ignored) {}
            // WebView needs a hardware-accelerated window; a service-created Presentation may not get one by default.
            try { w.setFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED); } catch (Throwable ignored) {}
            try {
                w.setBackgroundDrawable(new ColorDrawable(0xFF00AA00));  // DIAG: bright green — tells us the window renders
                w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
                w.setGravity(Gravity.FILL);
                w.getDecorView().setPadding(0, 0, 0, 0);
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.horizontalMargin = 0f; lp.verticalMargin = 0f;
                w.setAttributes(lp);
            } catch (Throwable ignored) {}
        }

        FrameLayout root = new FrameLayout(getContext());
        root.setBackgroundColor(0xFF00AA00);   // DIAG: green shows through if the WebView paints nothing

        web = new WebView(getContext());
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowFileAccessFromFileURLs(true);
        s.setAllowUniversalAccessFromFileURLs(true);
        web.setBackgroundColor(0x00000000);    // DIAG: transparent so green shows if the map doesn't render
        try { web.setLayerType(View.LAYER_TYPE_HARDWARE, null); } catch (Throwable ignored) {}
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onConsoleMessage(ConsoleMessage m) {
                Log.i(TAG, "web " + m.messageLevel() + ": " + m.message() + " @" + m.lineNumber());
                if (m.messageLevel() == ConsoleMessage.MessageLevel.ERROR) setStatus("JS: " + m.message());
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "AndroidMap");
        web.loadUrl(url);
        root.addView(web, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // DIAG: big native label — if the window renders at all, this shows even when the WebView doesn't.
        TextView big = new TextView(getContext());
        big.setTextColor(0xFFFF2020);
        big.setTextSize(44f);
        big.setGravity(Gravity.CENTER);
        big.setText("CLUSTER v1.1.5");
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.CENTER;
        root.addView(big, blp);

        status = new TextView(getContext());
        status.setTextColor(0xFFFFFFFF);
        status.setTextSize(14f);
        status.setBackgroundColor(0x80000000);
        status.setPadding(22, 16, 22, 16);
        status.setText(boot);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        root.addView(status, lp);

        setContentView(root);
    }

    private void setStatus(final String latest) {
        lastStatus = latest;
        if (status == null) return;
        status.post(new Runnable() { public void run() {
            status.setVisibility(View.VISIBLE);
            status.setText(boot + (latest == null || latest.isEmpty() ? "" : "\n" + latest));
        }});
    }

    private void nudgeResize() {
        if (web == null) return;
        // Force Leaflet to recompute its container size so tiles render in the Presentation window.
        final String js = "try{window.dispatchEvent(new Event('resize'));}catch(e){}";
        for (int delay : new int[]{300, 1200, 2600}) {
            web.postDelayed(new Runnable() { public void run() {
                try { web.evaluateJavascript(js, null); } catch (Throwable ignored) {}
            }}, delay);
        }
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
            Log.i(TAG, "map: " + s);
            if (s == null) return;
            if ("page-ready".equals(s)) {
                pageReady = true;
                nudgeResize();
                setStatus("page loaded — waiting for tiles");
                final Runnable r = onReady;
                if (r != null && web != null) web.post(r);
            } else if ("engine-ok".equals(s)) {
                setStatus("map OK");
                // tiles are drawing — fade the diagnostic line out so the cluster looks clean
                if (status != null) status.postDelayed(new Runnable() { public void run() {
                    status.setVisibility(View.GONE);
                }}, 6000);
            } else if (s.startsWith("size:")) {
                setStatus(s);          // e.g. "size:1920x720 tiles=37"  (tiles=0 => map file/engine problem)
            } else if (s.startsWith("engine-error")) {
                setStatus("map engine: " + s);
            } else {
                setStatus(s);          // fix, tileerror, etc.
            }
        }
    }
}
