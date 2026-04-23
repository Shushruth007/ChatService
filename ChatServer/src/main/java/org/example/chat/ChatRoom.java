package org.example.chat;

import javax.websocket.Session;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicInteger;

public class ChatRoom {
    int roomId;
    private static final ConcurrentHashMap<String, ChatUser> users = new ConcurrentHashMap<>();
    private AtomicInteger activeUsers = new AtomicInteger(0);

    public ChatRoom(int roomId) {
        this.roomId = roomId;
    }

    public void handleMessage(ChatMessage chatMessage){
        if (chatMessage.getMessageType().equals(ChatMessage.MessageType.JOIN)) {handleJoin(chatMessage);}
        if (chatMessage.getMessageType().equals(ChatMessage.MessageType.LEAVE)) {handleLeave(chatMessage);}
    }

    private void handleJoin(ChatMessage chatMessage) {
        if (users.containsKey(chatMessage.getUserId())) return;
        users.put(chatMessage.getUserId(), new ChatUser(chatMessage.getUserId(), chatMessage.getUsername()));
        activeUsers.incrementAndGet();
        System.out.println("User " + chatMessage.getUsername() + " joined chat room " + roomId );
    }

    private void handleLeave(ChatMessage chatMessage) {
        if (!users.containsKey(chatMessage.getUserId())) return;
        users.remove(chatMessage.getUsername());
        activeUsers.decrementAndGet();
        System.out.println("User " + chatMessage.getUsername() + " left chat room " + roomId);
    }
}
