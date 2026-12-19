package com.dave.tvremote;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Finds Google TV / Android TV sets on the Wi-Fi by the remote service they advertise. */
public class GoogleTvDiscovery {

    public static void scan(Context ctx, FireTvClient.Callback<List<Discovery.Device>> cb) {
        new GoogleTvDiscovery(ctx, cb).start();
    }

    private final NsdManager nsd;
    private final FireTvClient.Callback<List<Discovery.Device>> cb;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
    private final List<Discovery.Device> found = new ArrayList<>();
    private boolean resolving, done, searching;

    private GoogleTvDiscovery(Context ctx, FireTvClient.Callback<List<Discovery.Device>> cb) {
        nsd = ctx.getApplicationContext().getSystemService(NsdManager.class);
        this.cb = cb;
    }

    private final NsdManager.DiscoveryListener search = new NsdManager.DiscoveryListener() {
        @Override
        public void onServiceFound(NsdServiceInfo info) {
            main.post(() -> {
                queue.add(info);
                resolveNext();
            });
        }

        @Override
        public void onStartDiscoveryFailed(String type, int code) {
            main.post(() -> {
                searching = false;
                finish();
            });
        }

        @Override
        public void onDiscoveryStarted(String type) {
        }

        @Override
        public void onDiscoveryStopped(String type) {
        }

        @Override
        public void onStopDiscoveryFailed(String type, int code) {
        }

        @Override
        public void onServiceLost(NsdServiceInfo info) {
        }
    };

    private void start() {
        try {
            searching = true;
            nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, search);
        } catch (Exception e) {
            searching = false;
        }
        main.postDelayed(this::finish, 5000);
    }

    /** Android looks up one address at a time. */
    private void resolveNext() {
        if (resolving || done || queue.isEmpty()) return;
        resolving = true;
        nsd.resolveService(queue.poll(), new NsdManager.ResolveListener() {
            @Override
            public void onResolveFailed(NsdServiceInfo info, int code) {
                main.post(() -> {
                    resolving = false;
                    resolveNext();
                });
            }

            @Override
            public void onServiceResolved(NsdServiceInfo info) {
                main.post(() -> {
                    String ip = address(info);
                    boolean dup = false;
                    for (Discovery.Device d : found) if (d.ip.equals(ip)) dup = true;
                    if (ip != null && !dup) {
                        Discovery.Device d = new Discovery.Device();
                        d.ip = ip;
                        d.name = info.getServiceName();
                        found.add(d);
                    }
                    resolving = false;
                    resolveNext();
                });
            }
        });
    }

    private static String address(NsdServiceInfo info) {
        List<InetAddress> all = Build.VERSION.SDK_INT >= 34 ? info.getHostAddresses()
                : Collections.singletonList(info.getHost());
        for (InetAddress a : all) if (a instanceof Inet4Address) return a.getHostAddress();
        return null;
    }

    private void finish() {
        if (done) return;
        done = true;
        if (searching) {
            try {
                nsd.stopServiceDiscovery(search);
            } catch (Exception ignored) {
            }
        }
        cb.done(found, null);
    }
}
