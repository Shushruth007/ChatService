package org.example.sink;

import org.example.model.ChatMessageMetadata;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class WarmupSink implements MessageSink {

    private final ConcurrentHashMap<Long, Boolean> registered = new ConcurrentHashMap<>();
    private final AtomicInteger receivedCount      = new AtomicInteger(0);
    private final AtomicBoolean generationComplete = new AtomicBoolean(false);

    @Override
    public void register(ChatMessageMetadata metadata) {
        registered.put(metadata.getChatId(), Boolean.FALSE);
    }

    @Override
    public void onReceived(long chatId) {
        if (registered.replace(chatId, Boolean.FALSE, Boolean.TRUE)) {
            receivedCount.incrementAndGet();
        }
    }

    @Override
    public void markGenerationComplete() {
        generationComplete.set(true);
    }

    @Override
    public void awaitCompletion() throws InterruptedException {
        while (!generationComplete.get() || receivedCount.get() < registered.size()) {
            Thread.sleep(50);
        }
    }
}
