package org.example.chat;

import org.example.ChatMessage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import org.example.event.SqsListener;
import org.example.event.SqsPublisher;

import javax.websocket.CloseReason;
import javax.websocket.Session;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

public class ChatRoomService {

    private static final int ROOM_COUNT        = 20;
    private static final int PUBLISHER_THREADS = 10;
    private static final int LISTENER_THREADS  = 10;
    private static final int BROADCAST_THREADS = 100;

    private static SqsPublisher publisher;
    private static final Map<Integer, ChatRoom> rooms = new HashMap<>();
    private static final Set<Session> sessions = new CopyOnWriteArraySet<>();
    private static ExecutorService listenerExecutor;
    private static ExecutorService publisherExecutor;
    private static ExecutorService broadcastExecutor;
    private static final AtomicInteger receivedCount = new AtomicInteger();

    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    /** Called by AppLifecycleListener on webapp deploy. */
    public static synchronized void init() {
        if (publisher != null) return; // already initialized
        publisher         = new SqsPublisher();
        publisherExecutor = Executors.newFixedThreadPool(PUBLISHER_THREADS);
        listenerExecutor  = Executors.newFixedThreadPool(LISTENER_THREADS);
        broadcastExecutor = Executors.newFixedThreadPool(BROADCAST_THREADS);

        IntStream.range(0, PUBLISHER_THREADS).forEach(i -> publisherExecutor.submit(publisher));
        IntStream.range(1, ROOM_COUNT + 1).forEach(i -> rooms.put(i, new ChatRoom(i, publisher, broadcastExecutor)));
        IntStream.range(0, LISTENER_THREADS).forEach(i -> listenerExecutor.submit(new SqsListener(rooms)));
    }

    /** Called by AppLifecycleListener on webapp undeploy — shuts down all threads and SQS clients. */
    public static synchronized void shutdown() {
        if (publisher == null) return;
        listenerExecutor.shutdownNow();
        publisherExecutor.shutdownNow();
        broadcastExecutor.shutdownNow();
        try {
            if (!listenerExecutor.awaitTermination(5, TimeUnit.SECONDS))
                System.err.println("SqsListener did not terminate cleanly.");
            if (!publisherExecutor.awaitTermination(5, TimeUnit.SECONDS))
                System.err.println("SqsPublisher did not terminate cleanly.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        rooms.values().forEach(ChatRoom::shutdown);
        publisher = null;
    }

    // ---------------------------------------------------------------------------
    // Session lifecycle
    // ---------------------------------------------------------------------------

    public void handleOpenSession(Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) {
            handleInvalidRoom(session);
            return;
        }
        sessions.add(session);
    }

    public void handleCloseSession(Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) {
            handleInvalidRoom(session);
            return;
        }
        sessions.remove(session);
        rooms.get(roomId).removeSession(session);
    }

    // ---------------------------------------------------------------------------
    // Message handling
    // ---------------------------------------------------------------------------

    public void handleMessage(String message, Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) {
            handleInvalidRoom(session);
            return;
        }
        try {
            ChatMessage chatMessage = gson.fromJson(message, ChatMessage.class);
            if (!validMessage(chatMessage)) return;

            ChatRoom chatRoom = rooms.get(roomId);
            chatRoom.handleMessage(chatMessage, session);  // JOIN / LEAVE bookkeeping
            int count = receivedCount.incrementAndGet();
            if (count % 500 == 0) {
                System.out.println("Server received " + count + " messages");
            }

        } catch (JsonSyntaxException e) {
            System.err.println("JsonSyntaxException: " + e.getMessage());
            sendMessage(e.getMessage(), session);
        } catch (JsonParseException e) {
            System.err.println("JsonParseException: " + e.getMessage());
            sendMessage(e.getMessage(), session);
        } catch (Exception e) {
            System.err.println("Unexpected error: " + e.getMessage());
            sendMessage(e.getMessage(), session);
        }
    }

    // ---------------------------------------------------------------------------
    // Validation
    // ---------------------------------------------------------------------------

    private static boolean validMessage(ChatMessage chatMessage) {
        if (!validUserId(chatMessage.getUserId()))      return false;
        if (!validUsername(chatMessage.getUsername()))  return false;
        return validMessageBody(chatMessage.getMessage());
    }

    private static boolean validUserId(String userId) {
        try {
            int num = Integer.parseInt(userId);
            return num > 0 && num < 10000;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean validUsername(String username) {
        return username != null
                && username.length() > 3
                && username.length() < 20
                && username.matches("[A-Za-z0-9]+");
    }

    private static boolean validMessageBody(String message) {
        return message != null && !message.isEmpty() && message.length() < 500;
    }

    // ---------------------------------------------------------------------------
    // Helpers
    // ---------------------------------------------------------------------------

    private void sendMessage(String message, Session session) {
        try {
            session.getBasicRemote().sendText(message);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    private void handleInvalidRoom(Session session) {
        try {
            session.close(new CloseReason(
                    CloseReason.CloseCodes.CANNOT_ACCEPT, "This Room is Invalid"));
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}