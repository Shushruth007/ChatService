package org.example.sink;

import org.example.model.ChatMessageMetadata;

public interface MessageSink {
    void register(ChatMessageMetadata metadata);
    void onReceived(long chatId);
    /** Called by Messenger after RetryManager.awaitCompletion() — all messages for this session are SUCCESS or FAILED. */
    default void registerSession() {}
    default void onSessionComplete() {}
    void markGenerationComplete();
    void awaitCompletion() throws InterruptedException;
}
