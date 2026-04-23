package org.example.sink;

import org.example.model.ChatMessageMetadata;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;

public class SetupSink implements MessageSink {

    private final Set<Long> expected = ConcurrentHashMap.newKeySet();
    private final CountDownLatch latch;

    public SetupSink(int expectedCount) {
        this.latch = new CountDownLatch(expectedCount);
    }

    @Override
    public void register(ChatMessageMetadata metadata) {
        expected.add(metadata.getChatId());
    }

    @Override
    public void onReceived(long chatId) {
        if (expected.remove(chatId)) {
            latch.countDown();
        }
    }

    @Override public void markGenerationComplete() {}

    @Override
    public void awaitCompletion() throws InterruptedException {
        latch.await();
    }
}
