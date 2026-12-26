package com.samfox84.clustermap;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * Invisible launcher entry: tapping the icon just starts the background service, then finishes.
 * Nothing is ever shown on the centre screen.
 */
public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Intent svc = new Intent(this, ClusterService.class);
        try { startForegroundService(svc); } catch (Throwable t) { startService(svc); }
        finish();
    }
}
