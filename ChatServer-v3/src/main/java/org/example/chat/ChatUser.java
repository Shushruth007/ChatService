package org.example.chat;

import javax.websocket.Session;

public class ChatUser {

    private final String userId;
    private final String username;
    private final Session session;

    public ChatUser(String userId, String username, Session session) {
        this.userId   = userId;
        this.username = username;
        this.session  = session;
    }

    public String getUserId()   { return userId; }
    public String getUsername() { return username; }
    public Session getSession() { return session; }
}
