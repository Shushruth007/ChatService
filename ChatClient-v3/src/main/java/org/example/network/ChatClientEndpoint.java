package org.example.network;

import javax.websocket.*;

@ClientEndpoint
public class ChatClientEndpoint {

    private final MessageHandler handler;

    public ChatClientEndpoint(MessageHandler handler) {
        this.handler = handler;
    }

    @OnOpen
    public void onOpen(Session session) {}

    @OnMessage
    public void onMessage(String json, Session session) {
        handler.onMessage(json);
    }

    @OnClose
    public void onClose(Session session, CloseReason reason) {
        handler.onClose();
    }

    @OnError
    public void onError(Session session, Throwable throwable) {
        System.err.println("WebSocket error: " + throwable.getMessage());
    }
}
