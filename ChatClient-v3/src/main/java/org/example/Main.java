package org.example;

import org.example.chat.*;
import org.example.network.SessionPool;
import org.example.sink.LoadTestSink;
import org.example.sink.SetupSink;
import org.example.sink.WarmupSink;
import org.example.statistics.MetricsClient;
import org.example.statistics.StatAggregator;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public class Main {

    private static final String SERVER_IP            = System.getenv().getOrDefault("ALB_URL", "cs6650-chat-alb-v3-1852990516.us-west-2.elb.amazonaws.com");
    private static final int    TOTAL_ROOMS          = 20;
    private static final int    SESSIONS_PER_ROOM    = 5;
    private static final int    USER_POOL_SIZE       = 10_000;
    private static final int    MESSENGER_THREADS    = 20;
    private static final int    USER_SESSION_POOL_CAP = 200;
    private static final int    WARMUP_SESSION_COUNT    = 1_000;
    private static final int    LOAD_TEST_SESSION_COUNT = 1_734_000;

    public static void main(String[] args) throws Exception {
        String serverIp = args.length > 0 ? args[0] : SERVER_IP;
        if (serverIp.isBlank()) {
            System.err.println("Usage: java -jar ChatClient-v3.jar <alb-dns-name>");
            System.err.println("       or set ALB_URL env var");
            System.exit(1);
        }

        // ── Setup phase ──────────────────────────────────────────────────────
        SetupSink setupSink = new SetupSink(TOTAL_ROOMS);
        ChatListener chatListener = new ChatListener(serverIp, TOTAL_ROOMS);
        chatListener.setup(setupSink);  // blocks until all 20 listener JOINs echoed back

        // ── Initialise pools ─────────────────────────────────────────────────
        SessionPool sessionPool = new SessionPool(serverIp, SESSIONS_PER_ROOM, TOTAL_ROOMS);
        UserPool userPool = new UserPool(USER_POOL_SIZE);
        UserSessionPool userSessionPool = new UserSessionPool(USER_SESSION_POOL_CAP);
        AtomicLong chatIdCounter = new AtomicLong(1);

        UserSessionGenerator generator = new UserSessionGenerator(
                userPool, sessionPool, userSessionPool, chatIdCounter, TOTAL_ROOMS);

        // ── Start messenger threads ───────────────────────────────────────────
        List<Thread> messengers = new ArrayList<>();
        for (int i = 0; i < MESSENGER_THREADS; i++) {
            Thread t = new Thread(
                    new Messenger(userSessionPool, userPool, sessionPool),
                    "messenger-" + i);
            messengers.add(t);
            t.start();
        }

        // ── Warm-up phase ────────────────────────────────────────────────────
        WarmupSink warmupSink = new WarmupSink();
        chatListener.setActiveSink(warmupSink);

        Thread warmupGen = new Thread(() -> {
            try { generator.generate(WARMUP_SESSION_COUNT, warmupSink); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }, "warmup-generator");
        warmupGen.start();
        warmupGen.join();

        warmupSink.markGenerationComplete();
        warmupSink.awaitCompletion();
        System.out.println("Warm-up complete");

        // ── Load test phase ───────────────────────────────────────────────────
        LoadTestSink loadTestSink = new LoadTestSink();
        chatListener.setActiveSink(loadTestSink);

        Thread loadGen = new Thread(() -> {
            try { generator.generate(LOAD_TEST_SESSION_COUNT, loadTestSink); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }, "loadtest-generator");
        loadGen.start();
        loadGen.join();

        loadTestSink.markGenerationComplete();
        loadTestSink.awaitCompletion();
        System.out.println("Load test complete");

        // ── Shutdown ──────────────────────────────────────────────────────────
        for (int i = 0; i < MESSENGER_THREADS; i++) userSessionPool.putPoisonPill();
        for (Thread t : messengers) t.join();

        StatAggregator agg = new StatAggregator(loadTestSink);
        agg.writeCSV("results.csv");
        new MetricsClient(serverIp).fetchAndLog(agg.getTestStartMs(), agg.getTestEndMs());

        sessionPool.closeAll();
        chatListener.closeAll();
        System.exit(0);
    }
}
