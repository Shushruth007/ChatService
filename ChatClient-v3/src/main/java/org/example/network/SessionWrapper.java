package org.example.network;

import org.example.chat.RetryManager;

import javax.websocket.Session;

public class SessionWrapper {

    private final Session session;
    private final SessionHandler handler;

    public SessionWrapper(Session session, SessionHandler handler) {
        this.session = session;
        this.handler = handler;
    }

    public Session getSession()  { return session; }

    public void setActiveRetryManager(RetryManager rm) {
        handler.setActiveRetryManager(rm);
    }

    public void clearRetryManager() {
        handler.setActiveRetryManager(null);
    }
}
