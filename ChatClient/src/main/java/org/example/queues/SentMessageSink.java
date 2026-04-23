package org.example.queues;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.model.ChatMessage;
import org.example.model.ChatMessageMetadata;

import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class SentMessageSink {
    private final long initialRetryDelayMs = 500;
    private final long maxRetryDelayMs = 5000;
    private final int maxAttempts = 5;
    private final ConcurrentHashMap<Long, ChatMessageMetadata> pendingMessages = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ChatMessageMetadata> successfulMessages = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, ChatMessageMetadata> failedMessages = new ConcurrentHashMap<>();
    private final ScheduledExecutorService retryScheduler = Executors.newSingleThreadScheduledExecutor();

    private final MessageQueue messageQueue;
    private final int totalMessages;

    private Gson gson =  new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX") // 'X' handles ISO-8601 'Z' or offsets
            .create();;

    public SentMessageSink(MessageQueue messageQueue, int totalMessages) {
        this.messageQueue = messageQueue;
        this.totalMessages = totalMessages;
        startRetryTask();
    }

    public ConcurrentHashMap<Long, ChatMessageMetadata> getSuccessfulMessages() {
        return successfulMessages;
    }

    public ConcurrentHashMap<Long, ChatMessageMetadata> getFailedMessages() {
        return failedMessages;
    }

    public void messageReceived(String message) {
        ChatMessage chatMessage = gson.fromJson(message, ChatMessage.class);
//        System.out.println("Message Received: " + chatMessage);
        if (pendingMessages.containsKey(chatMessage.getChatId())){
            ChatMessageMetadata chatMessageMetadata = pendingMessages.get(chatMessage.getChatId());
            successfulMessages.put(chatMessageMetadata.getChatId(), chatMessageMetadata);
            chatMessageMetadata.acknowledgeMessage();
            pendingMessages.remove(chatMessage.getChatId());
        }
        if (failedMessages.containsKey(chatMessage.getChatId())) {
            ChatMessageMetadata chatMessageMetadata = failedMessages.get(chatMessage.getChatId());
            successfulMessages.put(chatMessage.getChatId(),  chatMessageMetadata);
            chatMessageMetadata.acknowledgeMessage();
            failedMessages.remove(chatMessage.getChatId());
        }
    }

    public void messageSent(ChatMessageMetadata message) {
        pendingMessages.put(message.getChatId(), message);
    }

    private void startRetryTask() {
        retryScheduler.scheduleAtFixedRate(this::retryPending, initialRetryDelayMs, initialRetryDelayMs, TimeUnit.MILLISECONDS);
    }

    private long computeRetryDelay(int attempt) {
        // Exponential backoff: delay = initial * 2^(attempt-1)
        long delay = initialRetryDelayMs * (1L << (attempt - 1));
        return Math.min(delay, maxRetryDelayMs);
    }

    private synchronized void retryPending() {
        System.out.println("Successful Messages: " + successfulMessages.size());
        System.out.println("Failed Messages: " + failedMessages.size());
        System.out.println("Pending Messages: " + pendingMessages.size());
        // check if all messages sent (with retries)
        if (successfulMessages.size() + failedMessages.size() >= totalMessages) {
            messageQueue.putPoisonPill();
        }
        this.getMessagesToRetry().forEach(messageQueue::queueMessage);
    }

    public Set<ChatMessageMetadata> getMessagesToRetry() {
        Set<ChatMessageMetadata> toRetry = new HashSet<>();
        for (Map.Entry<Long, ChatMessageMetadata> entry : pendingMessages.entrySet()) {
            ChatMessageMetadata chatMessageMetadata = entry.getValue();
            long now = System.currentTimeMillis();
            long elapsed = now - chatMessageMetadata.getLastSendTime();
            long retryDelay = computeRetryDelay(chatMessageMetadata.getAttempt());

            if (elapsed >= retryDelay) {
                if (chatMessageMetadata.getAttempt() >= maxAttempts) {
                    pendingMessages.remove(chatMessageMetadata.getChatId());
                    failedMessages.put(chatMessageMetadata.getChatId(), chatMessageMetadata);
                } else {
                    toRetry.add(chatMessageMetadata);
                }

            }
        }
        return toRetry;
    }

    /**
     * Shutdown the retry scheduler gracefully.
     */
    public void shutdown() {
        retryScheduler.shutdown();
        try {
            if (!retryScheduler.awaitTermination(5, TimeUnit.SECONDS)) {
                retryScheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            retryScheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
