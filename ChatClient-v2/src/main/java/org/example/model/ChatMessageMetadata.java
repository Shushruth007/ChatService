package org.example.model;

import org.example.ChatMessage;

import javax.websocket.Session;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public class ChatMessageMetadata {

    public enum MessageState { UNSENT, PENDING, SUCCESS, FAILED }

    private final long chatMessageId;
    private final ChatMessage chatMessage;
    private final int roomId;
    private Session session;
    private final AtomicInteger attempt = new AtomicInteger(0);
    private final AtomicReference<MessageState> state = new AtomicReference<>(MessageState.UNSENT);
    private final AtomicBoolean inQueue = new AtomicBoolean(false);
    private volatile long lastSendTime;
    private volatile long acknowledgedTime;

    public ChatMessageMetadata(Long chatMessageId, ChatMessage chatMessage, int roomId) {
        this.chatMessageId = chatMessageId;
        this.chatMessage = chatMessage;
        this.roomId = roomId;
    }

    public ChatMessage getChatMessage() {
        return chatMessage;
    }

    public int getRoomId() {
        return roomId;
    }

    public AtomicReference<MessageState> getState() {
        return state;
    }

    public void messageSent(Session session) {
        this.session = session;
        int newAttempt = this.attempt.incrementAndGet();
        this.lastSendTime = System.currentTimeMillis();
        this.inQueue.set(false); // message is no longer in the queue; allow re-queuing for next retry
        if (newAttempt == 1) {
            this.state.compareAndSet(MessageState.UNSENT, MessageState.PENDING);
        }
    }

    public void acknowledgeMessage() {
        this.acknowledgedTime = System.currentTimeMillis();
    }

    public int getAttempt() {
        return attempt.get();
    }

    public boolean isInQueue() {
        return inQueue.get();
    }

    public void setInQueue(boolean value) {
        inQueue.set(value);
    }

    /** Atomically claims the message for queuing. Returns true only if this caller won the race. */
    public boolean tryClaimForQueue() {
        return inQueue.compareAndSet(false, true);
    }

    public long getLastSendTime() {
        return lastSendTime;
    }

    public Long getChatId() {
        return chatMessageId;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ChatMessageMetadata that = (ChatMessageMetadata) o;
        return Objects.equals(chatMessage, that.chatMessage);
    }

    @Override
    public int hashCode() {
        return Objects.hash(chatMessage);
    }

    @Override
    public String toString() {
        return "ChatMessageMetadata{" +
                "chatMessageId=" + chatMessageId +
                ", chatMessage=" + chatMessage +
                ", roomId=" + roomId +
                ", state=" + state.get() +
                ", attempt=" + attempt +
                ", inQueue=" + inQueue.get() +
                ", lastSendTime=" + lastSendTime +
                ", acknowledgedTime=" + acknowledgedTime +
                '}';
    }

    public String toCSVRow(int statusCode) {
        Long latency = statusCode == 200 ? acknowledgedTime - lastSendTime : null;
        return acknowledgedTime + ","
                + chatMessage.getMessageType() + ","
                + latency + ","
                + statusCode + ","
                + roomId;
    }
}
