package org.example.network;

import org.example.queues.SentMessageSink;

import javax.websocket.*;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.*;

/**
 * Manages WebSocket sessions for rooms 1..20. Ensures each room has at most one open session.
 * Automatically reconnects if a session is closed unexpectedly or becomes unresponsive.
 */
public class SessionManager {

    private static final String SERVER_URI_TEMPLATE = "ws://18.213.113.77:8080/ChatServer/chat/%s";
    private static final int MIN_ROOM = 1;
    private static final int MAX_ROOM = 20;
    private static final long PING_INTERVAL_SECONDS = 30;
    private static final long STALE_CHECK_INTERVAL_SECONDS = 60;
    private static final long STALE_THRESHOLD_MILLIS = 90_000; // 90 seconds

    private final WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    private final ConcurrentHashMap<Integer, Session> sessionMap = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> lastPongTime = new ConcurrentHashMap<>(); // sessionId -> timestamp
    private final SentMessageSink sentMessageSink;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);

    public SessionManager(SentMessageSink sentMessageSink) {
        this.sentMessageSink = sentMessageSink;
        // Initial connection to all rooms
        for (int roomId = MIN_ROOM; roomId <= MAX_ROOM; roomId++) {
            getSession(roomId); // uses compute to create or return existing
        }
        // Start heartbeat tasks
        startHeartbeat();
    }

    /**
     * Returns a session for the given room. If the session is closed, missing, or considered unhealthy,
     * it attempts to reconnect and returns the new session (or null if connection fails).
     */
    public Session getSession(Integer roomId) {
        return sessionMap.compute(roomId, (key, existing) -> {
            // If existing session is open and considered healthy (will be checked later), return it.
            if (existing != null && existing.isOpen()) {
                return existing;
            }
            // Existing session is closed or null → need to reconnect
            if (existing != null) {
                // Clean up old session ID from tracking maps
                String oldId = existing.getId();
                lastPongTime.remove(oldId);
            }
            Session newSession = connect(roomId);
            if (newSession != null) {
                // Initialize last pong time for the new session
                lastPongTime.put(newSession.getId(), System.currentTimeMillis());
            }
            return newSession;
        });
    }

    /**
     * Establishes a new WebSocket session for the given room.
     */
    private Session connect(Integer roomId) {
        try {
            URI uri = URI.create(SERVER_URI_TEMPLATE.formatted(roomId));
            ChatClientEndpoint endpoint = new ChatClientEndpoint(this.sentMessageSink, this);
            Session session = container.connectToServer(endpoint, uri);
            System.out.println("Connected to " + uri);
            return session;
        } catch (DeploymentException | IOException e) {
            System.err.println("Failed to connect to room " + roomId + ": " + e.getMessage());
            return null;
        }
    }

    /**
     * Called by ChatClientEndpoint when a Pong message is received.
     */
    public void recordPong(String sessionId) {
        lastPongTime.put(sessionId, System.currentTimeMillis());
    }

    /**
     * Starts periodic heartbeat tasks.
     */
    private void startHeartbeat() {
        // Task 1: Send Ping to all open sessions
        Runnable pingSender = () -> {
            for (Map.Entry<Integer, Session> entry : sessionMap.entrySet()) {
                Session session = entry.getValue();
                if (session != null && session.isOpen()) {
                    try {
                        session.getBasicRemote().sendPing(ByteBuffer.allocate(0));
                    } catch (IOException e) {
                        // Sending ping failed → session is likely dead. Close it to trigger reconnection later.
                        try {
                            session.close();
                        } catch (IOException ex) {
                            // Ignore
                        }
                    }
                }
            }
        };

        // Task 2: Check for stale sessions (no recent pong) and reconnect
        Runnable staleChecker = () -> {
            long now = System.currentTimeMillis();
            for (Map.Entry<Integer, Session> entry : sessionMap.entrySet()) {
                Integer roomId = entry.getKey();
                Session session = entry.getValue();
                if (session != null && session.isOpen()) {
                    String sessionId = session.getId();
                    Long lastPong = lastPongTime.get(sessionId);
                    if (lastPong == null || (now - lastPong) > STALE_THRESHOLD_MILLIS) {
                        System.out.println("Session for room " + roomId + " is stale, reconnecting...");
                        // Calling getSession will replace the stale session with a new one
                        getSession(roomId);
                    }
                }
            }
        };

        scheduler.scheduleAtFixedRate(pingSender, PING_INTERVAL_SECONDS, PING_INTERVAL_SECONDS, TimeUnit.SECONDS);
        scheduler.scheduleAtFixedRate(staleChecker, STALE_CHECK_INTERVAL_SECONDS, STALE_CHECK_INTERVAL_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Closes all sessions gracefully and shuts down the heartbeat scheduler.
     */
    public void closeAll() {
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
        }

        sessionMap.forEach((roomId, session) -> {
            try {
                if (session.isOpen()) {
                    session.close();
                }
            } catch (IOException e) {
                System.err.println("Error closing session for room " + roomId + ": " + e.getMessage());
            }
        });
        sessionMap.clear();
        lastPongTime.clear();
    }
}