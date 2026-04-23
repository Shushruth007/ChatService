package org.example.stats;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public class StatsCollector {

    private static final StatsCollector INSTANCE = new StatsCollector();

    private final long startMs = System.currentTimeMillis();

    private final AtomicLong messagesReceived   = new AtomicLong();
    private final AtomicLong messagesBroadcast  = new AtomicLong();
    private final AtomicLong snsPublished       = new AtomicLong();
    private final AtomicLong snsErrors          = new AtomicLong();
    private final AtomicLong sqsErrors          = new AtomicLong();
    private final AtomicLong broadcastErrors    = new AtomicLong();
    private final AtomicInteger activeConnections = new AtomicInteger();

    private volatile double receivedPerSec  = 0;
    private volatile double broadcastPerSec = 0;
    private volatile long   lastSnapshotMs  = System.currentTimeMillis();
    private volatile long   lastReceived    = 0;
    private volatile long   lastBroadcast   = 0;

    private StatsCollector() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "stats-rate-calculator");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS);
    }

    private void tick() {
        long now     = System.currentTimeMillis();
        long elapsed = now - lastSnapshotMs;
        if (elapsed <= 0) return;

        long curReceived  = messagesReceived.get();
        long curBroadcast = messagesBroadcast.get();
        double secs       = elapsed / 1000.0;

        receivedPerSec  = (curReceived  - lastReceived)  / secs;
        broadcastPerSec = (curBroadcast - lastBroadcast) / secs;

        lastReceived   = curReceived;
        lastBroadcast  = curBroadcast;
        lastSnapshotMs = now;
    }

    public static StatsCollector get() { return INSTANCE; }

    public void incrementReceived()      { messagesReceived.incrementAndGet(); }
    public void incrementBroadcast()     { messagesBroadcast.incrementAndGet(); }
    public void incrementSnsPublished()  { snsPublished.incrementAndGet(); }
    public void incrementSnsError()      { snsErrors.incrementAndGet(); }
    public void incrementSqsError()      { sqsErrors.incrementAndGet(); }
    public void incrementBroadcastError(){ broadcastErrors.incrementAndGet(); }
    public void connectionOpened()       { activeConnections.incrementAndGet(); }
    public void connectionClosed()       { activeConnections.decrementAndGet(); }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uptimeSeconds",        (System.currentTimeMillis() - startMs) / 1000);
        m.put("activeConnections",    activeConnections.get());
        m.put("messagesReceivedTotal",    messagesReceived.get());
        m.put("messagesReceivedPerSec",   round1(receivedPerSec));
        m.put("messagesBroadcastTotal",   messagesBroadcast.get());
        m.put("messagesBroadcastPerSec",  round1(broadcastPerSec));
        m.put("snsPublishedTotal",    snsPublished.get());
        m.put("snsErrorsTotal",       snsErrors.get());
        m.put("sqsErrorsTotal",       sqsErrors.get());
        m.put("broadcastErrorsTotal", broadcastErrors.get());
        return m;
    }

    private static double round1(double v) {
        return Math.round(v * 10) / 10.0;
    }
}
