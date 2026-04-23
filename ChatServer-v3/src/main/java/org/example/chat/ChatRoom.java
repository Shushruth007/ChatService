package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.ChatMessage;
import org.example.MessageType;
import org.example.event.SnsPublisher;
import org.example.stats.StatsCollector;

import javax.websocket.Session;
import java.io.IOException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

public class ChatRoom {

    private static final String SERVER_ID = System.getenv().getOrDefault("SERVER_ID", "server-default");
    private static final AtomicInteger broadcastedCount = new AtomicInteger(0);

    private final int roomId;
    private final AtomicInteger activeUsers = new AtomicInteger(0);
    private final ConcurrentHashMap<String, ChatUser> users = new ConcurrentHashMap<>();
    private final Set<Session> sessions = new CopyOnWriteArraySet<>();

    private final LinkedBlockingQueue<String> broadcastQueue = new LinkedBlockingQueue<>();
    private final Thread drainThread;

    private final SnsPublisher sns;
    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    public ChatRoom(int roomId, SnsPublisher sns) {
        this.roomId      = roomId;
        this.sns         = sns;
        this.drainThread = new Thread(this::drain, "room-" + roomId + "-drain");
        this.drainThread.setDaemon(true);
        this.drainThread.start();
    }

    private void drain() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                String messageJson = broadcastQueue.take();

                for (Session session : sessions) {
                    if (!session.isOpen()) { removeSession(session); continue; }
                    try {
                        synchronized (session) {
                            session.getBasicRemote().sendText(messageJson);
                        }
                        StatsCollector.get().incrementBroadcast();
                    } catch (IOException e) {
                        System.err.println("Send error for session " + session.getId() + ": " + e.getMessage());
                        StatsCollector.get().incrementBroadcastError();
                        removeSession(session);
                    }
                }

                int count = broadcastedCount.incrementAndGet();
                if (count % 500 == 0) System.out.println("Server broadcasted " + count + " messages");

                ChatMessage msg = gson.fromJson(messageJson, ChatMessage.class);
                if (msg.getMessageType() == MessageType.LEAVE) {
                    ChatUser leaving = users.remove(msg.getUserId());
                    if (leaving != null) activeUsers.decrementAndGet();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void handleMessage(ChatMessage chatMessage, Session session) {
        if (chatMessage.getMessageType() == MessageType.JOIN) {
            users.put(chatMessage.getUserId(),
                    new ChatUser(chatMessage.getUserId(), chatMessage.getUsername(), session));
            activeUsers.incrementAndGet();
        }
        sessions.add(session);
        broadcastQueue.offer(gson.toJson(chatMessage));
        sns.publish(roomId, gson.toJson(chatMessage.toQueueMessage(SERVER_ID)));
    }

    public void broadcast(String messageJson) {
        broadcastQueue.offer(messageJson);
    }

    public void removeSession(Session session) {
        sessions.remove(session);
        users.entrySet().removeIf(e -> e.getValue().getSession() == session);
    }

    public void shutdown() {
        drainThread.interrupt();
        for (Session session : sessions) {
            try { if (session.isOpen()) session.close(); }
            catch (IOException e) { System.err.println("Error closing session: " + e.getMessage()); }
        }
        sessions.clear();
    }

    public int getRoomId()      { return roomId; }
    public int getActiveUsers() { return activeUsers.get(); }
}
