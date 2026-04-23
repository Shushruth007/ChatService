package org.example.chat;

import org.example.ChatMessage;
import org.example.MessageType;
import org.example.model.ChatMessageMetadata;
import org.example.model.User;
import org.example.network.SessionPool;
import org.example.network.SessionWrapper;
import org.example.sink.MessageSink;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

public class UserSessionGenerator {

    private static final int MIN_TEXTS = 1;
    private static final int MAX_TEXTS = 10;

    private final UserPool userPool;
    private final SessionPool sessionPool;
    private final UserSessionPool userSessionPool;
    private final AtomicLong chatIdCounter;
    private final int totalRooms;

    public UserSessionGenerator(UserPool userPool, SessionPool sessionPool,
                                UserSessionPool userSessionPool,
                                AtomicLong chatIdCounter, int totalRooms) {
        this.userPool        = userPool;
        this.sessionPool     = sessionPool;
        this.userSessionPool = userSessionPool;
        this.chatIdCounter   = chatIdCounter;
        this.totalRooms      = totalRooms;
    }

    public void generate(int count, MessageSink sink) throws InterruptedException {
        for (int i = 0; i < count; i++) {
            User user              = userPool.acquire();
            int roomId             = ThreadLocalRandom.current().nextInt(1, totalRooms + 1);
            SessionWrapper wrapper = sessionPool.acquire(roomId);

            List<ChatMessageMetadata> messages = buildMessages(user, roomId);
            messages.forEach(sink::register);
            sink.registerSession();

            RetryManager retryManager = new RetryManager(messages, wrapper);
            userSessionPool.put(new UserSession(user, roomId, wrapper, messages, retryManager, sink));

            if ((i + 1) % 1000 == 0) {
                System.out.println("Generator: created " + (i + 1) + " / " + count + " sessions");
            }
        }
    }

    private List<ChatMessageMetadata> buildMessages(User user, int roomId) {
        List<ChatMessageMetadata> messages = new ArrayList<>();
        int textCount = ThreadLocalRandom.current().nextInt(MIN_TEXTS, MAX_TEXTS + 1);

        messages.add(buildMessage(user, roomId, MessageType.JOIN, "join"));
        for (int i = 0; i < textCount; i++) {
            messages.add(buildMessage(user, roomId, MessageType.TEXT, "msg-" + i));
        }
        messages.add(buildMessage(user, roomId, MessageType.LEAVE, "leave"));

        return messages;
    }

    private ChatMessageMetadata buildMessage(User user, int roomId,
                                             MessageType type, String text) {
        ChatMessage msg = new ChatMessage();
        msg.setChatId(chatIdCounter.getAndIncrement());
        msg.setUserId(user.getUserId());
        msg.setUsername(user.getUsername());
        msg.setRoomId(roomId);
        msg.setMessage(text);
        msg.setMessageType(type);
        msg.setTimestamp(new Date());
        return new ChatMessageMetadata(msg);
    }
}
