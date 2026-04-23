package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import org.example.ChatMessage;
import org.example.event.SnsPublisher;
import org.example.event.SqsListener;
import org.example.stats.StatsCollector;

import javax.websocket.CloseReason;
import javax.websocket.Session;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

public class ChatRoomService {

    private static final int ROOM_COUNT        = 20;
    private static final int PUBLISHER_THREADS =
            Integer.parseInt(System.getenv().getOrDefault("PUBLISHER_THREADS", "10"));
    private static final int LISTENER_THREADS  =
            Integer.parseInt(System.getenv().getOrDefault("LISTENER_THREADS",  "10"));
    private static SnsPublisher snsPublisher;
    private static final Map<Integer, ChatRoom> rooms = new HashMap<>();
    private static ExecutorService listenerExecutor;
    private static ExecutorService publisherExecutor;
    private static final AtomicInteger receivedCount = new AtomicInteger(0);

    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    public static synchronized void init() {
        if (snsPublisher != null) return;
        System.out.printf("ChatRoomService init: PUBLISHER_THREADS=%d LISTENER_THREADS=%d%n",
                PUBLISHER_THREADS, LISTENER_THREADS);
        snsPublisher      = new SnsPublisher();
        publisherExecutor = Executors.newFixedThreadPool(PUBLISHER_THREADS);
        listenerExecutor  = Executors.newFixedThreadPool(LISTENER_THREADS);
        IntStream.range(0, PUBLISHER_THREADS).forEach(i -> publisherExecutor.submit(snsPublisher));
        IntStream.rangeClosed(1, ROOM_COUNT).forEach(i ->
                rooms.put(i, new ChatRoom(i, snsPublisher)));
        IntStream.range(0, LISTENER_THREADS).forEach(i ->
                listenerExecutor.submit(new SqsListener(rooms)));
    }

    public static synchronized void shutdown() {
        if (snsPublisher == null) return;
        listenerExecutor.shutdownNow();
        publisherExecutor.shutdownNow();
        try {
            listenerExecutor.awaitTermination(5, TimeUnit.SECONDS);
            publisherExecutor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        rooms.values().forEach(ChatRoom::shutdown);
        snsPublisher = null;
    }

    public void handleOpenSession(Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) { closeInvalidRoom(session); return; }
        StatsCollector.get().connectionOpened();
    }

    public void handleCloseSession(Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) { closeInvalidRoom(session); return; }
        rooms.get(roomId).removeSession(session);
        StatsCollector.get().connectionClosed();
    }

    public void handleMessage(String message, Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) { closeInvalidRoom(session); return; }
        try {
            ChatMessage chatMessage = gson.fromJson(message, ChatMessage.class);
            String validationError = validateMessage(chatMessage);
            if (validationError != null) {
                System.err.println("Validation failed [room=" + roomId + "]: " + validationError
                        + " — message=" + message);
                return;
            }

            rooms.get(roomId).handleMessage(chatMessage, session);

            StatsCollector.get().incrementReceived();
            int count = receivedCount.incrementAndGet();
            if (count % 500 == 0) System.out.println("Server received " + count + " messages");

        } catch (JsonParseException e) {
            sendError(e.getMessage(), session);
        } catch (Exception e) {
            System.err.println("Unexpected error: " + e.getMessage());
        }
    }

    /** Returns null if valid, or a human-readable reason string if invalid. */
    private static String validateMessage(ChatMessage msg) {
        try {
            int id = Integer.parseInt(msg.getUserId());
            if (id <= 0 || id > 10000) return "userId out of range: " + msg.getUserId();
        } catch (NumberFormatException e) {
            return "userId not numeric: " + msg.getUserId();
        }

        String username = msg.getUsername();
        if (username == null || username.length() <= 3 || username.length() >= 20)
            return "username invalid length: " + username;
        if (!username.matches("[A-Za-z0-9]+"))
            return "username contains invalid characters: " + username;

        String body = msg.getMessage();
        if (body == null || body.isEmpty()) return "message body is empty";
        if (body.length() >= 500) return "message body too long: " + body.length() + " chars";

        return null;
    }

    private void sendError(String message, Session session) {
        try { session.getBasicRemote().sendText(message); }
        catch (IOException e) { System.err.println("sendError failed: " + e.getMessage()); }
    }

    private void closeInvalidRoom(Session session) {
        try {
            session.close(new CloseReason(CloseReason.CloseCodes.CANNOT_ACCEPT, "Invalid room"));
        } catch (IOException e) {
            System.err.println("closeInvalidRoom failed: " + e.getMessage());
        }
    }
}
