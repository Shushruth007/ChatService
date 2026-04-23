package org.example.model;

import com.google.gson.annotations.SerializedName;

import java.util.Date;
import java.util.Objects;

public class ChatMessage {
    private long chatId;
    private String userId;
    private String username;
    private String message;

    // Gson can map ISO-8601 strings directly to Date
    // if the Gson instance is configured correctly.
    private Date timestamp;

    private MessageType messageType;

    public enum MessageType {
        @SerializedName("TEXT") TEXT,
        @SerializedName("JOIN") JOIN,
        @SerializedName("LEAVE") LEAVE
    }

    public long getChatId() {return chatId;}

    public void setChatId(long chatId) {this.chatId = chatId;}

    public String getUserId() { return userId; }
    public void setUserId(String userId) { this.userId = userId; }

    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public Date getTimestamp() { return timestamp; }
    public void setTimestamp(Date timestamp) { this.timestamp = timestamp; }

    public MessageType getMessageType() { return messageType; }
    public void setMessageType(MessageType messageType) { this.messageType = messageType; }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;

        ChatMessage that = (ChatMessage) o;

        // Compare fields - adjust based on what makes two messages "equal" in your context
        return Objects.equals(userId, that.userId) &&
                Objects.equals(username, that.username) &&
                Objects.equals(message, that.message) &&
                Objects.equals(timestamp, that.timestamp) &&
                messageType == that.messageType;
    }

    @Override
    public int hashCode() {
        return Objects.hash(userId, username, message, timestamp, messageType);
    }

    @Override
    public String toString() {
        return "ChatMessage{" +
                "chatId=" + chatId +
                "userId='" + userId + '\'' +
                ", username='" + username + '\'' +
                ", message='" + message + '\'' +
                ", timestamp=" + timestamp +
                ", messageType=" + messageType +
                '}';
    }
}