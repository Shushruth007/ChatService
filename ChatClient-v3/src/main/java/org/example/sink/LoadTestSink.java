package org.example.sink;

import org.example.model.ChatMessageMetadata;
import org.example.model.ChatMessageMetadata.MessageState;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public class LoadTestSink implements MessageSink {

    private final ConcurrentHashMap<Long, ChatMessageMetadata> registry = new ConcurrentHashMap<>();
    private final AtomicInteger receivedCount      = new AtomicInteger(0);
    private final AtomicInteger expectedSessions   = new AtomicInteger(0);
    private final AtomicInteger completedSessions  = new AtomicInteger(0);
    private final AtomicBoolean generationComplete = new AtomicBoolean(false);

    @Override
    public void register(ChatMessageMetadata metadata) {
        registry.put(metadata.getChatId(), metadata);
    }

    @Override
    public void registerSession() {
        expectedSessions.incrementAndGet();
    }

    @Override
    public void onSessionComplete() {
        completedSessions.incrementAndGet();
    }

    @Override
    public void onReceived(long chatId) {
        if (!registry.containsKey(chatId)) return;
        int n = receivedCount.incrementAndGet();
        if (n % 5000 == 0) {
            System.out.println("LoadTestSink received: " + n + " / " + registry.size());
        }
    }

    @Override
    public void markGenerationComplete() {
        generationComplete.set(true);
    }

    private static final long LISTENER_DRAIN_TIMEOUT_MS = 300_000;

    @Override
    public void awaitCompletion() throws InterruptedException {
        while (!generationComplete.get() || completedSessions.get() < expectedSessions.get()) {
            Thread.sleep(50);
        }
        long deadline = System.currentTimeMillis() + LISTENER_DRAIN_TIMEOUT_MS;
        while (receivedCount.get() < registry.size() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        System.out.println("Listener drain complete: received " + receivedCount.get() + " / " + registry.size());
    }

    public Collection<ChatMessageMetadata> getAllMessages() {
        return registry.values();
    }

    public int getReceivedCount() { return receivedCount.get(); }
    public int getTotalRegistered() { return registry.size(); }
}
