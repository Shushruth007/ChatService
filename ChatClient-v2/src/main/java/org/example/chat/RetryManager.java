package org.example.chat;

import org.example.model.ChatMessageMetadata;
import org.example.queues.MessageQueue;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import static org.example.model.ChatMessageMetadata.MessageState.*;

public class RetryManager {

    private final long initialRetryDelayMs = 1_200_000; // 20 minutes
    private final int  maxAttempts         = 3;

    private final SentMessageSink sink;
    private final ScheduledExecutorService retryScheduler = Executors.newSingleThreadScheduledExecutor();

    public RetryManager(SentMessageSink sink) {
        this.sink = sink;
    }

    public void start() {
        retryScheduler.scheduleAtFixedRate(
                this::retryPending, 60_000, 60_000, TimeUnit.MILLISECONDS);
    }

    public void retryNow(ChatMessageMetadata message) {
        if (message.getAttempt() >= maxAttempts) {
            if (message.getState().compareAndSet(PENDING, FAILED)) {
                sink.getFailedCount().incrementAndGet();
                checkCompletion();
            }
        } else {
            if (!sink.getCompletionSignaled().get() && message.tryClaimForQueue()) {
                sink.getRoomQueues().get(message.getRoomId()).queueMessage(message);
            }
        }
    }

    public void checkCompletion() {
        if (sink.getSuccessCount().get() + sink.getFailedCount().get() >= sink.getTotalMessages()) {
            if (sink.getCompletionSignaled().compareAndSet(false, true)) {
                sink.getRoomQueues().values().forEach(MessageQueue::putPoisonPill);
            }
        }
    }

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

    // ---------------------------------------------------------------------------
    // Private helpers
    // ---------------------------------------------------------------------------

    private void retryPending() {
        int pending = sink.getMessages().size() - sink.getSuccessCount().get() - sink.getFailedCount().get();
        System.out.println("Successful: " + sink.getSuccessCount()
                + " Failed: " + sink.getFailedCount()
                + " Pending: " + pending);
        if (pending > 0 && pending < 15) {
            sink.getPendingMessages().forEach(m -> System.out.println("  [PENDING] " + m));
        }
        Set<ChatMessageMetadata> toRetry = getMessagesToRetry();
        if (!toRetry.isEmpty()) {
            System.out.println("Retrying " + toRetry.size() + " messages");
        }
        for (ChatMessageMetadata msg : toRetry) {
            sink.getRoomQueues().get(msg.getRoomId()).queueMessage(msg);
        }
        checkCompletion();
    }

    private Set<ChatMessageMetadata> getMessagesToRetry() {
        Set<ChatMessageMetadata> toRetry = new HashSet<>();
        for (ChatMessageMetadata metadata : sink.getPendingMessages()) {
            long elapsed = System.currentTimeMillis() - metadata.getLastSendTime();
            long retryDelay = computeRetryDelay(metadata.getAttempt());

            if (elapsed >= retryDelay) {
                if (metadata.getAttempt() >= maxAttempts) {
                    if (metadata.getState().compareAndSet(PENDING, FAILED)) {
                        sink.getFailedCount().incrementAndGet();
                        checkCompletion();
                    }
                } else {
                    if (!sink.getCompletionSignaled().get() && metadata.tryClaimForQueue()) {
                        toRetry.add(metadata);
                    }
                }
            }
        }
        return toRetry;
    }

    private long computeRetryDelay(int attempt) {
        return initialRetryDelayMs / (1L << (attempt - 1));
    }
}
