package org.example.endpoints;

import org.example.chat.ChatRoomService;

import javax.websocket.*;
import javax.websocket.server.PathParam;
import javax.websocket.server.ServerEndpoint;

@ServerEndpoint("/chat/{roomId}")
public class ChatRoomEndpoint {

    private static final ChatRoomService service = new ChatRoomService();

    @OnOpen
    public void onOpen(Session session, @PathParam("roomId") String roomId) {
        service.handleOpenSession(session, Integer.valueOf(roomId));
    }

    @OnMessage
    public void onMessage(String message, Session session, @PathParam("roomId") String roomId) {
        service.handleMessage(message, session,  Integer.valueOf(roomId));
    }

    @OnClose
    public void onClose(Session session, @PathParam("roomId") String roomId) {
        service.handleCloseSession(session,  Integer.valueOf(roomId));
    }

    @OnError
    public void onError(Session session, Throwable error, @PathParam("roomId") String roomId) {
        error.printStackTrace();
    }

}
