package org.example.network;

import org.example.chat.ChatMessageListener;

import javax.websocket.*;

@ClientEndpoint
public class ChatClientEndpoint {
    private final int roomId;
    private final ChatMessageListener chatMessageListener;
    private final SessionManager sessionManager;

    public ChatClientEndpoint(int roomId, ChatMessageListener chatMessageListener, SessionManager sessionManager) {
        this.roomId = roomId;
        this.chatMessageListener = chatMessageListener;
        this.sessionManager = sessionManager;
    }

    @OnOpen
    public void onOpen(Session session) {
        System.out.println("Connected to server. Session ID: " + session.getId());
    }

    @OnMessage
    public void onMessage(String message, Session session) {
        chatMessageListener.enqueue(roomId, message);
    }

    // New handler for Pong messages
    @OnMessage
    public void onPong(PongMessage pong, Session session) {
        sessionManager.recordPong(session.getId());
    }

    @OnClose
    public void onClose(Session session, CloseReason reason) {
        System.out.println("Disconnected from server. Reason: " + reason.getReasonPhrase());
    }

    @OnError
    public void onError(Session session, Throwable error) {
        System.err.println("WebSocket error: " + error.getMessage());
        error.printStackTrace();
    }
}
