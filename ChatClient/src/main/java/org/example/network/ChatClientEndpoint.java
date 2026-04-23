package org.example.network;
import org.example.queues.SentMessageSink;

import javax.websocket.*;

@ClientEndpoint
public class ChatClientEndpoint {
    private final SentMessageSink sentMessageSink;
    private final SessionManager sessionManager;   // new field

    public ChatClientEndpoint(SentMessageSink sentMessageSink, SessionManager sessionManager) {
        this.sentMessageSink = sentMessageSink;
        this.sessionManager = sessionManager;      // store reference
    }

    @OnOpen
    public void onOpen(Session session) {
        System.out.println("Connected to server. Session ID: " + session.getId());
    }

    @OnMessage
    public void onMessage(String message, Session session) {
        sentMessageSink.messageReceived(message);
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