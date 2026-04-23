package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.ChatMessage;
import org.example.MessageType;
import org.example.model.ChatMessageMetadata;
import org.example.network.ChatClientEndpoint;
import org.example.network.ListenerHandler;
import org.example.sink.MessageSink;
import org.example.sink.SetupSink;

import javax.websocket.*;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class ChatListener {

    private final String serverUriTemplate;
    private final int totalRooms;
    private final AtomicReference<MessageSink> activeSink = new AtomicReference<>();
    private final Map<Integer, Session> sessions = new HashMap<>();
    private final WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    private static final long PING_INTERVAL_MS = 30_000;
    private static final ByteBuffer EMPTY_PING  = ByteBuffer.allocate(0);

    private final LinkedBlockingQueue<Long> inboundQueue = new LinkedBlockingQueue<>();
    private final Thread drainer;
    private final Thread keepAlive;

    public ChatListener(String serverIp, int totalRooms) {
        this.serverUriTemplate = "ws://" + serverIp + "/ChatServer-v3/chat/%d";
        this.totalRooms        = totalRooms;
        this.drainer   = new Thread(this::drain,     "listener-drainer");
        this.keepAlive = new Thread(this::pingAll,   "listener-keepalive");
        this.drainer.setDaemon(true);
        this.keepAlive.setDaemon(true);
        this.drainer.start();
        this.keepAlive.start();
    }

    private void pingAll() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(PING_INTERVAL_MS);
                for (Session s : sessions.values()) {
                    if (s != null && s.isOpen()) {
                        try { s.getBasicRemote().sendPing(EMPTY_PING.duplicate()); }
                        catch (IOException ignored) {}
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Called by ListenerHandler — returns immediately, WebSocket I/O thread is not blocked. */
    public void onMessage(long chatId) {
        inboundQueue.offer(chatId);
    }

    private void drain() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                Long chatId = inboundQueue.poll(100, TimeUnit.MILLISECONDS);
                if (chatId == null) continue;
                MessageSink sink = activeSink.get();
                if (sink != null) sink.onReceived(chatId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    public void setActiveSink(MessageSink sink) {
        activeSink.set(sink);
    }

    public void setup(SetupSink setupSink) throws Exception {
        setActiveSink(setupSink);

        for (int roomId = 1; roomId <= totalRooms; roomId++) {
            Session session = connect(roomId);
            sessions.put(roomId, session);

            long chatId = -roomId;
            ChatMessageMetadata meta = buildJoin(chatId, roomId);
            setupSink.register(meta);
            meta.markSent();
            sendMessage(session, meta.getChatMessage());
        }

        setupSink.awaitCompletion();
        System.out.println("ChatListener setup complete — all " + totalRooms + " rooms joined");
    }

    public void closeAll() {
        drainer.interrupt();
        keepAlive.interrupt();
        sessions.values().forEach(s -> {
            try { if (s.isOpen()) s.close(); } catch (IOException ignored) {}
        });
    }

    public void reconnect(int roomId) {
        try {
            Session session = connect(roomId);
            sessions.put(roomId, session);
            sendMessage(session, buildJoin(-roomId, roomId).getChatMessage());
            System.out.println("ChatListener reconnected room " + roomId);
        } catch (Exception e) {
            System.err.println("ChatListener reconnect failed for room " + roomId + ": " + e.getMessage());
        }
    }

    private Session connect(int roomId) throws Exception {
        URI uri = URI.create(serverUriTemplate.formatted(roomId));
        return container.connectToServer(new ChatClientEndpoint(new ListenerHandler(this, roomId)), uri);
    }

    private void sendMessage(Session session, ChatMessage msg) throws IOException {
        session.getBasicRemote().sendText(gson.toJson(msg));
    }

    private ChatMessageMetadata buildJoin(long chatId, int roomId) {
        ChatMessage join = new ChatMessage();
        join.setChatId(chatId);
        join.setUserId("1");
        join.setUsername("listenerBot");
        join.setRoomId(roomId);
        join.setMessage("join");
        join.setMessageType(MessageType.JOIN);
        join.setTimestamp(new Date());
        return new ChatMessageMetadata(join);
    }
}
