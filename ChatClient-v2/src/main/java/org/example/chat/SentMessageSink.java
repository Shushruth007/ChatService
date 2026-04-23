package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.ChatMessage;
import org.example.model.ChatMessageMetadata;
import org.example.queues.MessageQueue;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.example.model.ChatMessageMetadata.MessageState.*;

public class SentMessageSink {

    private final ConcurrentHashMap<Long, ChatMessageMetadata> messages = new ConcurrentHashMap<>();
    private final AtomicInteger successCount       = new AtomicInteger();
    private final AtomicInteger failedCount        = new AtomicInteger();
    private final AtomicBoolean completionSignaled = new AtomicBoolean(false);
    private final Map<Integer, MessageQueue> roomQueues;
    private final int totalMessages;

    private final RetryManager retryManager;
    private final ExecutorService consumerPool;

    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    public SentMessageSink(Map<Integer, MessageQueue> roomQueues, int totalMessages, ChatMessageListener listener) {
        this.roomQueues   = roomQueues;
        this.totalMessages = totalMessages;
        this.retryManager = new RetryManager(this);
        this.consumerPool = Executors.newFixedThreadPool(listener.getRoomQueues_Incoming().size()); // 1 consumer per room
        retryManager.start();
        startConsumers(listener);
    }

    // ---------------------------------------------------------------------------
    // Send / receive
    // ---------------------------------------------------------------------------

    public void messageSent(ChatMessageMetadata message) {
        messages.put(message.getChatId(), message);
    }

    public void messageReceived(String json) {
        ChatMessage chatMessage = gson.fromJson(json, ChatMessage.class);
        ChatMessageMetadata metadata = messages.get(chatMessage.getChatId());
        if (metadata == null) {
            System.out.println("No messages found for chatId: " + chatMessage.getChatId());
            return;
        }

        if (metadata.getState().compareAndSet(PENDING, SUCCESS)) {
            metadata.acknowledgeMessage();
            successCount.incrementAndGet();
            retryManager.checkCompletion();
        }
        if (metadata.getState().compareAndSet(FAILED, SUCCESS)) {
            metadata.acknowledgeMessage();
            successCount.incrementAndGet();
            failedCount.decrementAndGet();
        }
    }

    public void retryNow(ChatMessageMetadata message) {
        retryManager.retryNow(message);
    }

    // ---------------------------------------------------------------------------
    // Lifecycle
    // ---------------------------------------------------------------------------

    public void shutdown() {
        consumerPool.shutdownNow();
        retryManager.shutdown();
    }

    // ---------------------------------------------------------------------------
    // Stats
    // ---------------------------------------------------------------------------

    public Collection<ChatMessageMetadata> getPendingMessages() {
        return messages.values().stream()
                .filter(m -> m.getState().get() == PENDING)
                .collect(Collectors.toList());
    }

    public Collection<ChatMessageMetadata> getSuccessfulMessages() {
        return messages.values().stream()
                .filter(m -> m.getState().get() == SUCCESS)
                .collect(Collectors.toList());
    }

    public Collection<ChatMessageMetadata> getFailedMessages() {
        return messages.values().stream()
                .filter(m -> m.getState().get() == FAILED)
                .collect(Collectors.toList());
    }

    // ---------------------------------------------------------------------------
    // Getters for RetryManager
    // ---------------------------------------------------------------------------

    public ConcurrentHashMap<Long, ChatMessageMetadata> getMessages()     { return messages; }
    public Map<Integer, MessageQueue>                   getRoomQueues()   { return roomQueues; }
    public AtomicInteger                                getSuccessCount() { return successCount; }
    public AtomicInteger                                getFailedCount()  { return failedCount; }
    public AtomicBoolean                               getCompletionSignaled() { return completionSignaled; }
    public int                                          getTotalMessages() { return totalMessages; }

    // ---------------------------------------------------------------------------
    // Private
    // ---------------------------------------------------------------------------

    private void startConsumers(ChatMessageListener listener) {
        for (Map.Entry<Integer, BlockingQueue<String>> entry : listener.getRoomQueues_Incoming().entrySet()) {
            BlockingQueue<String> queue = entry.getValue();
            consumerPool.submit(() -> {
                while (!Thread.currentThread().isInterrupted()) {
                    try {
                        messageReceived(queue.take());
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } catch (Exception e) {
                        System.err.println("Consumer error for room " + entry.getKey() + ": " + e.getMessage());
                    }
                }
            });
        }
    }
}
