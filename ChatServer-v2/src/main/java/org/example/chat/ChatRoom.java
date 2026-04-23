package org.example.chat;

import org.example.ChatMessage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.MessageType;
import org.example.event.SqsPublisher;

import javax.websocket.Session;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

public class ChatRoom {

    private static final AtomicInteger broadcastedCount = new AtomicInteger();

    private final int roomId;
    private final AtomicInteger activeUsers = new AtomicInteger(0);
    private final ConcurrentHashMap<String, ChatUser> users = new ConcurrentHashMap<>();
    private final Set<Session> sessions = new CopyOnWriteArraySet<>();

    private static final String SERVER_ID = System.getenv().getOrDefault("SERVER_ID", "server-default");

    private final SqsPublisher sqs;
    private final ExecutorService broadcastPool;

    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    public ChatRoom(int roomId, SqsPublisher sqs, ExecutorService broadcastPool) {
        this.roomId        = roomId;
        this.sqs           = sqs;
        this.broadcastPool = broadcastPool;
    }

    // ---------------------------------------------------------------------------
    // Message handling
    // ---------------------------------------------------------------------------

    public void handleMessage(ChatMessage chatMessage, Session session) {
        if (chatMessage.getMessageType().equals(MessageType.JOIN)) handleJoin(chatMessage, session);
        sessions.add(session);
        publishMessageToQueue(chatMessage);
    }

    private void handleJoin(ChatMessage chatMessage, Session session) {
        users.put(chatMessage.getUserId(),
                new ChatUser(chatMessage.getUserId(), chatMessage.getUsername(), session));
        activeUsers.incrementAndGet();
    }

    // ---------------------------------------------------------------------------
    // Broadcast & publish
    // ---------------------------------------------------------------------------

    /**
     * Called by this room's SqsListener after it polls a message off the queue.
     * Delivers the raw JSON to every open session currently in the room.
     */
    public void removeSession(Session session) {
        sessions.remove(session);
        users.entrySet().removeIf(e -> e.getValue().getSession() == session);
    }

    public void broadcast(String messageJson) {
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Session session : sessions) {
            if (!session.isOpen()) {
                removeSession(session);
                continue;
            }
            futures.add(CompletableFuture.runAsync(() -> {
                synchronized (session) {
                    try {
                        session.getBasicRemote().sendText(messageJson);
                    } catch (IOException e) {
                        System.err.println("Broadcast failed for session "
                                + session.getId() + " in room " + roomId + ": " + e.getMessage());
                        removeSession(session);
                    }
                }
            }, broadcastPool));
        }
        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        int count = broadcastedCount.incrementAndGet();
        if (count % 500 == 0) {
            System.out.println("Server broadcasted " + count + " messages");
        }
        // Apply LEAVE after broadcasting so the leaving client receives the ack first
        ChatMessage msg = gson.fromJson(messageJson, ChatMessage.class);
        if (msg.getMessageType() == MessageType.LEAVE) {
            ChatUser leaving = users.remove(msg.getUserId());
            if (leaving != null) {
                activeUsers.decrementAndGet();
            }
        }
    }

    /**
     * Enqueues the raw JSON message onto this room's SQS queue.
     * The listener will poll it back and call broadcast().
     */
    public void publishMessageToQueue(ChatMessage chatMessage) {
        sqs.sendMessage(roomId, gson.toJson(chatMessage.toQueueMessage(SERVER_ID)));
    }

    // ---------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------

    /**
     * Stops the listener thread cleanly. Call this when the room is being
     * torn down (e.g. during application shutdown).
     */
    public void shutdown() {
        for (Session session : sessions) {
            try {
                if (session.isOpen()) session.close();
            } catch (IOException e) {
                System.err.println("Error closing session in room " + roomId + ": " + e.getMessage());
            }
        }
        sessions.clear();
    }

    // ---------------------------------------------------------------------------
    // Accessors
    // ---------------------------------------------------------------------------

    public int getRoomId()      { return roomId; }
    public int getActiveUsers() { return activeUsers.get(); }
}