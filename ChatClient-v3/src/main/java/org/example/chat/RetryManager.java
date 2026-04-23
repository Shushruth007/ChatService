package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.model.ChatMessageMetadata;
import org.example.model.ChatMessageMetadata.MessageState;
import org.example.network.SessionWrapper;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class RetryManager {

    private static final long RETRY_DELAY_MS = 5_000;
    private static final int  MAX_ATTEMPTS   = 3;

    private final List<ChatMessageMetadata> messages;
    private final SessionWrapper sessionWrapper;
    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    private final CountDownLatch latch;

    public RetryManager(List<ChatMessageMetadata> messages, SessionWrapper sessionWrapper) {
        this.messages       = messages;
        this.sessionWrapper = sessionWrapper;
        this.latch          = new CountDownLatch(messages.size());
    }

    public void onAck(long chatId) {
        for (ChatMessageMetadata msg : messages) {
            if (msg.getChatId() != chatId) continue;
            if (!msg.getState().compareAndSet(MessageState.PENDING, MessageState.SUCCESS)) return;
            msg.setAckTime(System.currentTimeMillis());
            latch.countDown();
            return;
        }
    }

    public void awaitCompletion() throws InterruptedException {
        while (true) {
            if (latch.await(RETRY_DELAY_MS, TimeUnit.MILLISECONDS)) return;
            retryOrFail();
            if (latch.getCount() == 0) return;
        }
    }

    private void retryOrFail() {
        for (ChatMessageMetadata msg : messages) {
            if (msg.getState().get() != MessageState.PENDING) continue;

            if (msg.getAttempt() >= MAX_ATTEMPTS) {
                if (!msg.getState().compareAndSet(MessageState.PENDING, MessageState.FAILED)) continue;
                latch.countDown();
                continue;
            }

            msg.incrementAttempt();
            try {
                sessionWrapper.getSession().getBasicRemote()
                        .sendText(gson.toJson(msg.getChatMessage()));
            } catch (IOException e) {
                System.err.println("Retry send failed for chatId=" + msg.getChatId()
                        + ": " + e.getMessage());
            }
        }
    }
}
