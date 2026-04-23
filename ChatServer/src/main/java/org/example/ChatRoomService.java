package org.example;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.JsonSyntaxException;
import org.example.chat.ChatMessage;
import org.example.chat.ChatRoom;
import org.example.chat.ChatUser;

import javax.websocket.CloseReason;
import javax.websocket.Session;
import java.io.IOException;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.stream.IntStream;

public class ChatRoomService {
    private static HashMap<Integer, ChatRoom> rooms = new HashMap<>();
    private static final Set<Session> sessions = new CopyOnWriteArraySet<>();
    private static ConcurrentHashMap<Session, ChatUser> users = new ConcurrentHashMap<>();

    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX") // 'X' handles ISO-8601 'Z' or offsets
            .create();;

    public ChatRoomService() {
        IntStream.range(0, 21).forEach(i -> rooms.put(i, new ChatRoom(i)));
    }


    public void handleOpenSession(Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) handleInvalidRoom(session);
        sessions.add(session);
    }

    public void handleMessage(String message, Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) handleInvalidRoom(session);
        try {
            ChatMessage chatMessage = gson.fromJson(message, ChatMessage.class);
            if (!validMessage(chatMessage)) return;
            ChatRoom chatRoom = rooms.get(roomId);
            chatRoom.handleMessage(chatMessage);
            sendMessage(message, session); // send message back
        } catch (JsonSyntaxException e) {
            // Catch specific syntax errors in the JSON structure
            System.err.println("JsonSyntaxException: " + e.getMessage());
            // Log the error or inform the user
            sendMessage(e.getMessage(), session);
        } catch (JsonParseException e) {
            // Catch more general parsing errors, potentially from custom deserializers
            System.err.println("JsonParseException: " + e.getMessage());
            sendMessage(e.getMessage(), session);
        } catch (Exception e) {
            // Catch any other unexpected exceptions
            System.err.println("An unexpected error occurred: " + e.getMessage());
            sendMessage(e.getMessage(), session);
        }
    }

    private void sendMessage(String message, Session session) {
        try {
            session.getBasicRemote().sendText(message);
        } catch (IOException e) {
            e.printStackTrace();
        }

    }

    private static boolean validMessage(ChatMessage chatMessage){
        if (!validUserId(chatMessage.getUserId())) return false;
        if (!validUsername(chatMessage.getUsername())) return false;
        return validMessage(chatMessage.getMessage());
    }

    private static boolean validUserId(String userId) {
        try {
            int num = Integer.parseInt(userId);
            if (num > 0 && num < 10000) return true;
        } catch (NumberFormatException e) {
            return false;
        }
        return false;
    }

    private static boolean validUsername(String username){
        return username.length() > 3 && username.length() < 20 && username.matches("[A-Za-z0-9]+");
    }

    private static boolean validMessage(String message){
        return !(message.isEmpty()) && message.length() < 500;
    }

    private void handleInvalidRoom(Session session) {
        try {
            session.close(new CloseReason(CloseReason.CloseCodes.CANNOT_ACCEPT, "This Room is Invalid")); // close session
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void handleCloseSession(Session session, Integer roomId) {
        if (!rooms.containsKey(roomId)) handleInvalidRoom(session);
        sessions.remove(session);
    }
}
