package org.example.model;

import org.example.ChatMessage;

import java.util.concurrent.atomic.AtomicReference;

public class ChatMessageMetadata {

    public enum MessageState { UNSENT, PENDING, SUCCESS, FAILED }

    private final ChatMessage chatMessage;
    private final AtomicReference<MessageState> state = new AtomicReference<>(MessageState.UNSENT);
    private int attempt = 0;
    private volatile long sentAt;    // epoch-ms of first send, never overwritten
    private volatile long sendTime;  // epoch-ms of most-recent send (updated on retry)
    private volatile long ackTime;

    public ChatMessageMetadata(ChatMessage chatMessage) {
        this.chatMessage = chatMessage;
    }

    public void markSent() {
        state.compareAndSet(MessageState.UNSENT, MessageState.PENDING);
        long now = System.currentTimeMillis();
        sentAt   = now;
        sendTime = now;
        attempt++;
    }

    public void incrementAttempt() {
        attempt++;
        sendTime = System.currentTimeMillis();
    }

    public void setAckTime(long time) {
        ackTime = time;
    }

    public long getLatencyMs() {
        return ackTime > 0 ? ackTime - sendTime : -1;
    }

    public ChatMessage getChatMessage()              { return chatMessage; }
    public long getChatId()                          { return chatMessage.getChatId(); }
    public AtomicReference<MessageState> getState()  { return state; }
    public int getAttempt()                          { return attempt; }
    public long getSentAt()                           { return sentAt; }
    public long getSendTime()                        { return sendTime; }
    public long getAckTime()                         { return ackTime; }

    @Override
    public String toString() {
        return "ChatMessageMetadata{chatId=" + getChatId()
                + ", type=" + chatMessage.getMessageType()
                + ", state=" + state.get()
                + ", attempt=" + attempt + "}";
    }
}
