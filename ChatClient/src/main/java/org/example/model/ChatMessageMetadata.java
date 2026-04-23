package org.example.model;

import javax.websocket.Session;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

public class ChatMessageMetadata {
    private final long chatMessageId;
    private final ChatMessage chatMessage;
    private final int roomId;
    private Session session;
    private AtomicInteger attempt;
    private volatile long lastSendTime;
    private volatile long acknowledgedTime;


    public ChatMessageMetadata(Long chatMessageId, ChatMessage chatMessage, int roomId) {
        this.chatMessageId = chatMessageId;
        this.chatMessage = chatMessage;
        this.roomId = roomId;
        this.attempt = new AtomicInteger(0);
    }

    public ChatMessage getChatMessage() {
        return chatMessage;
    }

    public int getRoomId() {
        return roomId;
    }

    public void messageSent(Session session) {
        this.setSession(session);
        this.increaseAttempt();
        this.lastSendTime = System.currentTimeMillis();
    }

    public void acknowledgeMessage() {
        this.acknowledgedTime = System.currentTimeMillis();
    }

    private void increaseAttempt() {
        this.attempt.incrementAndGet();
    }
    public int getAttempt() {
        return attempt.get();
    }
    public long getLastSendTime() {
        return lastSendTime;
    }

    private void setSession(Session session) {
        this.session = session;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;

        ChatMessageMetadata that = (ChatMessageMetadata) o;

        // Compare fields that define the identity of this metadata
        return Objects.equals(chatMessage, that.chatMessage);
    }

    @Override
    public int hashCode() {
        return Objects.hash(chatMessage);
    }

    public Long getChatId() {
        return chatMessageId;
    }

    @Override
    public String toString() {
        return "ChatMessageMetadata{" +
                "chatMessageId=" + chatMessageId +
                ", chatMessage=" + chatMessage +
                ", roomId=" + roomId +
                ", attempt=" + attempt +
                ", lastSendTime=" + lastSendTime +
                ", acknowledgedTime=" + acknowledgedTime +
                '}';
    }

    public String toCSVRow(int statusCode) {
        Long latency;
        if (statusCode == 200) {
            latency = this.acknowledgedTime - this.lastSendTime;
        }  else {latency = null;}

        return  this.acknowledgedTime + ","
                + this.getChatMessage().getMessageType() +","
                + latency + ","
                + statusCode + ","
                + this.roomId;
    }
}
