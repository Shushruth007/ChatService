package org.example.endpoints;

import org.example.chat.ChatRoomService;

import javax.websocket.*;
import javax.websocket.server.PathParam;
import javax.websocket.server.ServerEndpoint;

@ServerEndpoint("/chat/{roomId}")
public class ChatRoomEndpoint {

    private final ChatRoomService service = new ChatRoomService();

    @OnOpen
    public void onOpen(Session session, @PathParam("roomId") Integer roomId) {
        service.handleOpenSession(session, roomId);
    }

    @OnMessage
    public void onMessage(String message, Session session, @PathParam("roomId") Integer roomId) {
        service.handleMessage(message, session, roomId);
    }

    @OnClose
    public void onClose(Session session, @PathParam("roomId") Integer roomId) {
        service.handleCloseSession(session, roomId);
    }

    @OnError
    public void onError(Session session, Throwable throwable) {
        System.err.println("WebSocket error on session " + session.getId()
                + ": " + throwable.getMessage());
    }
}
