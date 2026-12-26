package com.samfox84.clustermap;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Starts the cluster map service automatically when the car boots. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        Intent svc = new Intent(ctx, ClusterService.class);
        try { ctx.startForegroundService(svc); } catch (Throwable t) { ctx.startService(svc); }
    }
}
