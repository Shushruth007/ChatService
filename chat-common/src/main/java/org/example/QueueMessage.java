package org.example;

import java.util.Date;
import java.util.Objects;

public class QueueMessage {

    private long messageId;
    private String roomId;
    private String userId;
    private String username;
    private String message;
    private Date timestamp;
    private MessageType messageType;
    private String serverId;
    private String clientIp;

    public QueueMessage() {}

    public QueueMessage(long messageId, String roomId, String userId, String username,
                        String message, Date timestamp, MessageType messageType,
                        String serverId, String clientIp) {
        this.messageId   = messageId;
        this.roomId      = roomId;
        this.userId      = userId;
        this.username    = username;
        this.message     = message;
        this.timestamp   = timestamp;
        this.messageType = messageType;
        this.serverId    = serverId;
        this.clientIp    = clientIp;
    }

    public long getMessageId()               { return messageId; }
    public void setMessageId(long messageId) { this.messageId = messageId; }

    public String getRoomId()                { return roomId; }
    public void setRoomId(String roomId)     { this.roomId = roomId; }

    public String getUserId()                { return userId; }
    public void setUserId(String userId)     { this.userId = userId; }

    public String getUsername()                  { return username; }
    public void setUsername(String username)     { this.username = username; }

    public String getMessage()                   { return message; }
    public void setMessage(String message)       { this.message = message; }

    public Date getTimestamp()                   { return timestamp; }
    public void setTimestamp(Date timestamp)     { this.timestamp = timestamp; }

    public MessageType getMessageType()                      { return messageType; }
    public void setMessageType(MessageType messageType)      { this.messageType = messageType; }

    public String getServerId()                  { return serverId; }
    public void setServerId(String serverId)     { this.serverId = serverId; }

    public String getClientIp()                  { return clientIp; }
    public void setClientIp(String clientIp)     { this.clientIp = clientIp; }

    public ChatMessage toChatMessage() {
        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(messageId);
        chatMessage.setRoomId(Integer.parseInt(roomId));
        chatMessage.setUserId(userId);
        chatMessage.setUsername(username);
        chatMessage.setMessage(message);
        chatMessage.setTimestamp(timestamp);
        chatMessage.setMessageType(messageType);
        chatMessage.setClientIp(clientIp);
        return chatMessage;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        QueueMessage that = (QueueMessage) o;
        return messageId == that.messageId &&
                Objects.equals(roomId, that.roomId) &&
                Objects.equals(userId, that.userId) &&
                Objects.equals(username, that.username) &&
                Objects.equals(message, that.message) &&
                Objects.equals(timestamp, that.timestamp) &&
                messageType == that.messageType &&
                Objects.equals(serverId, that.serverId) &&
                Objects.equals(clientIp, that.clientIp);
    }

    @Override
    public int hashCode() {
        return Objects.hash(messageId, roomId, userId, username, message,
                timestamp, messageType, serverId, clientIp);
    }

    @Override
    public String toString() {
        return "QueueMessage{" +
                "messageId=" + messageId +
                ", roomId='" + roomId + '\'' +
                ", userId='" + userId + '\'' +
                ", username='" + username + '\'' +
                ", message='" + message + '\'' +
                ", timestamp=" + timestamp +
                ", messageType=" + messageType +
                ", serverId='" + serverId + '\'' +
                ", clientIp='" + clientIp + '\'' +
                '}';
    }
}
