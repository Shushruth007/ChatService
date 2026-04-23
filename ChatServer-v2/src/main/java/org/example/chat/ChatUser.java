package org.example.chat;

import javax.websocket.Session;

public class ChatUser {
    String userId;
    String userName;
    Session session;

    public ChatUser(String userId, String userName, Session session) {
        this.userId = userId;
        this.userName = userName;
        this.session = session;
    }

    public Session getSession() { return session; }
}
