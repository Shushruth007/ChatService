package org.example.db;

import org.example.MessageType;
import org.example.QueueMessage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;

public class BatchWriter implements Runnable {

    private static final int BATCH_SIZE        = 50;
    private static final int FLUSH_INTERVAL_MS = 100;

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

    private final LinkedBlockingQueue<QueueMessage> messageQueue = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<QueueMessage> sessionQueue = new LinkedBlockingQueue<>();

    public void enqueueMessage(QueueMessage msg) {
        messageQueue.offer(msg);
    }

    public void enqueueSession(QueueMessage msg) {
        sessionQueue.offer(msg);
    }

    @Override
    public void run() {
        System.out.println("BatchWriter started");

        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(FLUSH_INTERVAL_MS);
                flushMessages();
                flushSessions();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        // final flush on shutdown
        flushMessages();
        flushSessions();
        System.out.println("BatchWriter stopped");
    }

    private void flushMessages() {
        List<QueueMessage> batch = new ArrayList<>();
        messageQueue.drainTo(batch, BATCH_SIZE);
        if (batch.isEmpty()) return;

        try {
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
                    stmt.setTimestamp(9, msg.getTimestamp() != null ? new Timestamp(msg.getTimestamp().getTime()) : null);
                    stmt.addBatch();
                }
                stmt.executeBatch();
                System.out.println("Flushed " + batch.size() + " messages to DB");
            }
        } catch (SQLException e) {
            System.err.println("Batch message insert failed: " + e.getMessage());
        }
    }

    private void flushSessions() {
        List<QueueMessage> batch = new ArrayList<>();
        sessionQueue.drainTo(batch, BATCH_SIZE);
        if (batch.isEmpty()) return;

        List<QueueMessage> joins  = batch.stream().filter(m -> m.getMessageType() == MessageType.JOIN).toList();
        List<QueueMessage> leaves = batch.stream().filter(m -> m.getMessageType() == MessageType.LEAVE).toList();

        if (!joins.isEmpty())  batchInsertSessions(joins);
        if (!leaves.isEmpty()) batchCloseSessions(leaves);
    }

    private void batchInsertSessions(List<QueueMessage> joins) {
        try {
            Connection conn = DbConnection.get();
            try (PreparedStatement stmt = conn.prepareStatement(INSERT_SESSION)) {
                for (QueueMessage msg : joins) {
                    stmt.setString(1, msg.getUserId());
                    stmt.setString(2, msg.getUsername());
                    stmt.setInt(3, Integer.parseInt(msg.getRoomId()));
                    stmt.setString(4, msg.getServerId());
                    stmt.setString(5, msg.getClientIp());
                    stmt.setTimestamp(6, msg.getTimestamp() != null ? new Timestamp(msg.getTimestamp().getTime()) : null);
                    stmt.addBatch();
                }
                stmt.executeBatch();
            }
        } catch (SQLException e) {
            System.err.println("Batch session insert failed: " + e.getMessage());
        }
    }

    private void batchCloseSessions(List<QueueMessage> leaves) {
        try {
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
            }
        } catch (SQLException e) {
            System.err.println("Batch session close failed: " + e.getMessage());
        }
    }
}
