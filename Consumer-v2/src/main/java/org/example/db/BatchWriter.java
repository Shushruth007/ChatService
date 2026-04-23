package org.example.db;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.example.MessageType;
import org.example.QueueMessage;
import org.example.stats.ConsumerStats;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;

public class BatchWriter implements Runnable {

    private static final int BATCH_SIZE        =
            Integer.parseInt(System.getenv().getOrDefault("BATCH_SIZE",        "500"));
    private static final int FLUSH_INTERVAL_MS =
            Integer.parseInt(System.getenv().getOrDefault("FLUSH_INTERVAL_MS", "500"));

    private static final String INSERT_MESSAGE = """
            INSERT INTO messages (chat_id, room_id, user_id, username, message, message_type, server_id, client_ip, timestamp)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (chat_id) DO NOTHING
            """;

    private static final String INSERT_SESSION = """
            INSERT INTO user_sessions (user_id, username, room_id, server_id, client_ip, joined_at)
            VALUES (?, ?, ?, ?, ?, ?)
            ON CONFLICT DO NOTHING
            """;

    private static final String CLOSE_SESSION = """
            UPDATE user_sessions
            SET left_at = ?,
                duration_secs = EXTRACT(EPOCH FROM (? - joined_at))::INT
            WHERE user_id = ? AND room_id = ? AND left_at IS NULL
            """;

    private final LinkedBlockingQueue<QueueMessage> messageQueue  = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<QueueMessage> sessionQueue  = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<QueueMessage> overflowQueue = new LinkedBlockingQueue<>();

    private final CircuitBreaker circuitBreaker = CircuitBreaker.of("db", CircuitBreakerConfig.custom()
            .failureRateThreshold(50)
            .minimumNumberOfCalls(3)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .permittedNumberOfCallsInHalfOpenState(1)
            .slidingWindowSize(6)
            .recordExceptions(SQLException.class, RuntimeException.class)
            .build());

    private final AtomicLong totalRowsWritten  = new AtomicLong(0);
    private final AtomicLong startTimeMs       = new AtomicLong(System.currentTimeMillis());
    private long lastLoggedMilestone = 0;

    public BatchWriter() {
        circuitBreaker.getEventPublisher()
                .onStateTransition(e -> System.out.printf(
                        "CircuitBreaker: %s -> %s%n",
                        e.getStateTransition().getFromState(),
                        e.getStateTransition().getToState()));
    }

    public void enqueueMessage(QueueMessage msg) { messageQueue.offer(msg); }
    public void enqueueSession(QueueMessage msg) { sessionQueue.offer(msg); }

    @Override
    public void run() {
        System.out.printf("BatchWriter started: BATCH_SIZE=%d FLUSH_INTERVAL_MS=%d%n",
                BATCH_SIZE, FLUSH_INTERVAL_MS);
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(FLUSH_INTERVAL_MS);
                drainOverflow();
                flushMessages();
                flushSessions();
                logThroughput();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        drainOverflow();
        flushMessages();
        flushSessions();
        System.out.println("BatchWriter stopped");
    }

    // ── Overflow drain ────────────────────────────────────────────────────────

    /** When circuit recovers, move buffered messages back into the main queues. */
    private void drainOverflow() {
        if (overflowQueue.isEmpty()) return;
        if (circuitBreaker.getState() != CircuitBreaker.State.CLOSED) return;

        List<QueueMessage> pending = new ArrayList<>();
        overflowQueue.drainTo(pending);
        for (QueueMessage msg : pending) {
            if (msg.getMessageType() == MessageType.TEXT)  messageQueue.offer(msg);
            else                                           sessionQueue.offer(msg);
        }
        System.out.printf("CircuitBreaker: drained %d overflow messages back to queues%n", pending.size());
    }

    // ── Flush helpers ─────────────────────────────────────────────────────────

    private void flushMessages() {
        List<QueueMessage> batch = new ArrayList<>();
        messageQueue.drainTo(batch, BATCH_SIZE);
        if (batch.isEmpty()) return;
        tryWrite(batch, this::writeMessages);
    }

    private void flushSessions() {
        List<QueueMessage> batch = new ArrayList<>();
        sessionQueue.drainTo(batch, BATCH_SIZE);
        if (batch.isEmpty()) return;
        tryWrite(batch, this::writeSessions);
    }

    private void tryWrite(List<QueueMessage> batch, DbWrite write) {
        try {
            circuitBreaker.executeCheckedRunnable(() -> write.run(batch));
            int n = batch.size();
            totalRowsWritten.addAndGet(n);
            ConsumerStats.get().incrementDbRows(n);
        } catch (CallNotPermittedException e) {
            overflowQueue.addAll(batch);
            System.err.printf("CircuitBreaker OPEN: queued %d messages to overflow (overflow size=%d)%n",
                    batch.size(), overflowQueue.size());
        } catch (Throwable e) {
            System.err.println("DB write failed: " + e.getMessage());
        }
    }

    @FunctionalInterface
    private interface DbWrite {
        void run(List<QueueMessage> batch) throws SQLException;
    }

    // ── DB write implementations ──────────────────────────────────────────────

    private void writeMessages(List<QueueMessage> batch) throws SQLException {
        Connection conn = DbConnection.get();
        try (PreparedStatement stmt = conn.prepareStatement(INSERT_MESSAGE)) {
            for (QueueMessage msg : batch) {
                stmt.setLong(1, msg.getMessageId());
                stmt.setInt(2, Integer.parseInt(msg.getRoomId()));
                stmt.setString(3, msg.getUserId());
                stmt.setString(4, msg.getUsername());
                stmt.setString(5, msg.getMessage());
                stmt.setString(6, msg.getMessageType().name());
                stmt.setString(7, msg.getServerId());
                stmt.setString(8, msg.getClientIp());
                stmt.setTimestamp(9, msg.getTimestamp() != null
                        ? new Timestamp(msg.getTimestamp().getTime()) : null);
                stmt.addBatch();
            }
            stmt.executeBatch();
        }
    }

    private void writeSessions(List<QueueMessage> batch) throws SQLException {
        List<QueueMessage> joins  = batch.stream().filter(m -> m.getMessageType() == MessageType.JOIN).toList();
        List<QueueMessage> leaves = batch.stream().filter(m -> m.getMessageType() == MessageType.LEAVE).toList();
        if (!joins.isEmpty())  writeJoins(joins);
        if (!leaves.isEmpty()) writeLeaves(leaves);
    }

    private void writeJoins(List<QueueMessage> joins) throws SQLException {
        Connection conn = DbConnection.get();
        try (PreparedStatement stmt = conn.prepareStatement(INSERT_SESSION)) {
            for (QueueMessage msg : joins) {
                stmt.setString(1, msg.getUserId());
                stmt.setString(2, msg.getUsername());
                stmt.setInt(3, Integer.parseInt(msg.getRoomId()));
                stmt.setString(4, msg.getServerId());
                stmt.setString(5, msg.getClientIp());
                stmt.setTimestamp(6, msg.getTimestamp() != null
                        ? new Timestamp(msg.getTimestamp().getTime()) : null);
                stmt.addBatch();
            }
            stmt.executeBatch();
            totalRowsWritten.addAndGet(joins.size());
        }
    }

    private void writeLeaves(List<QueueMessage> leaves) throws SQLException {
        Connection conn = DbConnection.get();
        try (PreparedStatement stmt = conn.prepareStatement(CLOSE_SESSION)) {
            for (QueueMessage msg : leaves) {
                Timestamp leftAt = msg.getTimestamp() != null
                        ? new Timestamp(msg.getTimestamp().getTime())
                        : new Timestamp(System.currentTimeMillis());
                stmt.setTimestamp(1, leftAt);
                stmt.setTimestamp(2, leftAt);
                stmt.setString(3, msg.getUserId());
                stmt.setInt(4, Integer.parseInt(msg.getRoomId()));
                stmt.addBatch();
            }
            stmt.executeBatch();
            totalRowsWritten.addAndGet(leaves.size());
        }
    }

    // ── Logging ───────────────────────────────────────────────────────────────

    private void logThroughput() {
        long total = totalRowsWritten.get();
        long milestone = (total / 10_000) * 10_000;
        if (milestone > 0 && milestone != lastLoggedMilestone) {
            lastLoggedMilestone = milestone;
            long now = System.currentTimeMillis();
            System.out.printf("Consumer write throughput: %.1f rows/sec (total=%d)%n",
                    total * 1000.0 / (now - startTimeMs.get()), total);
        }
    }
}
