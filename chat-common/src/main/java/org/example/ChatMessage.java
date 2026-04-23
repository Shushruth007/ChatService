package org.example;

import java.util.Date;
import java.util.Objects;

public class ChatMessage {
    private long chatId;
    private int roomId;
    private String userId;
    private String username;
    private String message;
    private Date timestamp;
    private MessageType messageType;
    private String clientIp;

    public long getChatId() { return chatId; }
    public void setChatId(long chatId) { this.chatId = chatId; }

    public int getRoomId() { return roomId; }
    public void setRoomId(int roomId) { this.roomId = roomId; }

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

    public String getClientIp() { return clientIp; }
    public void setClientIp(String clientIp) { this.clientIp = clientIp; }

    public QueueMessage toQueueMessage(String serverId) {
        return new QueueMessage(chatId, String.valueOf(roomId), userId, username,
                message, timestamp, messageType, serverId, clientIp);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        ChatMessage that = (ChatMessage) o;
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
                ", roomId=" + roomId +
                ", userId='" + userId + '\'' +
                ", username='" + username + '\'' +
                ", message='" + message + '\'' +
                ", timestamp=" + timestamp +
                ", messageType=" + messageType +
                ", clientIp='" + clientIp + '\'' +
                '}';
    }
}
