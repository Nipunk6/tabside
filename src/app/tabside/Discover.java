package app.tabside;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Handler;
import java.net.InetAddress;
import java.util.ArrayDeque;

/** Finds Macs running Tabside on this network. */
final class Discover {
    interface Found { void found(String name, String host, int port); }

    private final NsdManager nsd;
    private final Handler main;
    private final Found found;
    private final ArrayDeque<NsdServiceInfo> waiting = new ArrayDeque<>();
    private boolean resolving;
    private NsdManager.DiscoveryListener running;

    Discover(Context c, Handler main, Found f) {
        nsd = (NsdManager) c.getSystemService(Context.NSD_SERVICE);
        this.main = main;
        found = f;
    }

    void start() {
        if (running != null || nsd == null) return;
        running = new NsdManager.DiscoveryListener() {
            @Override public void onStartDiscoveryFailed(String t, int e) { main.post(() -> running = null); }
            @Override public void onStopDiscoveryFailed(String t, int e) { }
            @Override public void onDiscoveryStarted(String t) { }
            @Override public void onDiscoveryStopped(String t) { }
            @Override public void onServiceLost(NsdServiceInfo s) { }
            @Override public void onServiceFound(NsdServiceInfo s) { main.post(() -> { waiting.add(s); next(); }); }
        };
        try {
            nsd.discoverServices("_tabside._tcp", NsdManager.PROTOCOL_DNS_SD, running);
        } catch (RuntimeException e) { running = null; }
    }

    void stop() {
        NsdManager.DiscoveryListener l = running;
        running = null;
        waiting.clear();
        if (l != null) try { nsd.stopServiceDiscovery(l); } catch (RuntimeException ignored) { }
    }

    /** Android looks up one address at a time. */
    @SuppressWarnings("deprecation")
    private void next() {
        if (resolving || waiting.isEmpty()) return;
        resolving = true;
        try {
            nsd.resolveService(waiting.poll(), new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo s, int e) { main.post(() -> { resolving = false; next(); }); }
                @Override public void onServiceResolved(NsdServiceInfo s) {
                    InetAddress a = s.getHost();
                    String host = a == null ? null : a.getHostAddress();
                    main.post(() -> {
                        resolving = false;
                        if (host != null && host.indexOf(':') < 0) found.found(s.getServiceName(), host, s.getPort());
                        next();
                    });
                }
            });
        } catch (RuntimeException e) { resolving = false; }
    }
}
