package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.model.ChatMessageMetadata;
import org.example.network.SessionPool;
import org.example.network.SessionWrapper;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;

public class Messenger implements Runnable {

    private static final int LEAVE_DRAIN_DELAY_MS = 5;

    private static final AtomicLong completedSessions = new AtomicLong(0);
    private static final AtomicLong totalLatencyMs    = new AtomicLong(0);

    private final UserSessionPool userSessionPool;
    private final UserPool userPool;
    private final SessionPool sessionPool;
    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    public Messenger(UserSessionPool userSessionPool, UserPool userPool, SessionPool sessionPool) {
        this.userSessionPool = userSessionPool;
        this.userPool        = userPool;
        this.sessionPool     = sessionPool;
    }

    @Override
    public void run() {
        while (true) {
            try {
                UserSession userSession = userSessionPool.take();
                if (userSession == UserSessionPool.POISON_PILL) return;
                process(userSession);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void process(UserSession userSession) throws InterruptedException {
        long start = System.currentTimeMillis();
        SessionWrapper wrapper = userSession.getSessionWrapper();
        wrapper.setActiveRetryManager(userSession.getRetryManager());

        for (ChatMessageMetadata msg : userSession.getMessages()) {
            msg.markSent();
            try {
                wrapper.getSession().getBasicRemote()
                        .sendText(gson.toJson(msg.getChatMessage()));
            } catch (IOException e) {
                System.err.println("Send failed for chatId=" + msg.getChatId()
                        + ": " + e.getMessage());
            }
        }

        userSession.getRetryManager().awaitCompletion();
        userSession.getSink().onSessionComplete();

        Thread.sleep(LEAVE_DRAIN_DELAY_MS);
        wrapper.clearRetryManager();
        sessionPool.release(userSession.getRoomId(), wrapper);
        userPool.release(userSession.getUser());

        long elapsed = System.currentTimeMillis() - start;
        long done = completedSessions.incrementAndGet();
        totalLatencyMs.addAndGet(elapsed);
        if (done % 500 == 0) {
            long avg = totalLatencyMs.get() / done;
            System.out.println("Sessions completed: " + done + "  avg session time: " + avg + "ms");
        }
    }
}
