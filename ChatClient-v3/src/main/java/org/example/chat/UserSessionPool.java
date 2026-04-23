package org.example.chat;

import java.util.concurrent.LinkedBlockingQueue;

public class UserSessionPool {

    public static final UserSession POISON_PILL =
            new UserSession(null, -1, null, null, null, null);

    private final LinkedBlockingQueue<UserSession> queue;

    public UserSessionPool(int capacity) {
        this.queue = new LinkedBlockingQueue<>(capacity);
    }

    public void put(UserSession session) throws InterruptedException {
        queue.put(session);
    }

    public UserSession take() throws InterruptedException {
        return queue.take();
    }

    public void putPoisonPill() throws InterruptedException {
        queue.put(POISON_PILL);
    }
}
