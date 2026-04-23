package org.example.stats;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public class ConsumerStats {

    private static final ConsumerStats INSTANCE = new ConsumerStats();
    private static final int LOG_INTERVAL_SECS = 10;

    private final long startMs = System.currentTimeMillis();

    private final AtomicLong messagesConsumed = new AtomicLong();
    private final AtomicLong dbRowsWritten    = new AtomicLong();
    private final AtomicLong sqsErrors        = new AtomicLong();
    private final AtomicLong dbErrors         = new AtomicLong();

    private volatile long lastLogMs       = System.currentTimeMillis();
    private volatile long lastConsumed    = 0;
    private volatile long lastDbRows      = 0;

    private ConsumerStats() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "consumer-stats-logger");
            t.setDaemon(true);
            return t;
        });
        scheduler.scheduleAtFixedRate(this::log, LOG_INTERVAL_SECS, LOG_INTERVAL_SECS, TimeUnit.SECONDS);
    }

    private void log() {
        long now     = System.currentTimeMillis();
        long elapsed = now - lastLogMs;
        if (elapsed <= 0) return;

        long curConsumed = messagesConsumed.get();
        long curDbRows   = dbRowsWritten.get();
        double secs      = elapsed / 1000.0;

        double consumedPerSec = (curConsumed - lastConsumed) / secs;
        double dbRowsPerSec   = (curDbRows   - lastDbRows)   / secs;

        System.out.printf(
            "{\"event\":\"consumer_stats\",\"uptimeSecs\":%d," +
            "\"consumedTotal\":%d,\"consumedPerSec\":%.1f," +
            "\"dbRowsTotal\":%d,\"dbRowsPerSec\":%.1f," +
            "\"sqsErrors\":%d,\"dbErrors\":%d}%n",
            (now - startMs) / 1000,
            curConsumed, consumedPerSec,
            curDbRows,   dbRowsPerSec,
            sqsErrors.get(), dbErrors.get()
        );

        lastConsumed = curConsumed;
        lastDbRows   = curDbRows;
        lastLogMs    = now;
    }

    public static ConsumerStats get() { return INSTANCE; }

    public void incrementConsumed() { messagesConsumed.incrementAndGet(); }
    public void incrementDbRows(int n) { dbRowsWritten.addAndGet(n); }
    public void incrementSqsError()  { sqsErrors.incrementAndGet(); }
    public void incrementDbError()   { dbErrors.incrementAndGet(); }
}
