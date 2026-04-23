package org.example.event;

import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

public class SqsPublisher implements Runnable {

    private static final String QUEUE_URL              = "https://sqs.us-east-1.amazonaws.com/949744447842/ChatMessageQueue.fifo";
    private static final String MESSAGE_GROUP_TEMPLATE = "chatRoom%dMessageGroup.fifo";
    private static final int    BATCH_SIZE             = 10;
    private static final int    QUEUE_CAPACITY         = 500_000;

    private static final AtomicInteger queuedCount = new AtomicInteger();

    private final SqsClient sqsClient = SqsClient.create();
    private final LinkedBlockingQueue<SendMessageBatchRequestEntry> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);

    public void sendMessage(int roomNo, String messageBody) {
        try {
            queue.put(SendMessageBatchRequestEntry.builder()
                    .id(UUID.randomUUID().toString())
                    .messageBody(messageBody)
                    .messageGroupId(String.format(MESSAGE_GROUP_TEMPLATE, roomNo))
                    .messageDeduplicationId(UUID.randomUUID().toString())
                    .build());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        int count = queuedCount.incrementAndGet();
        if (count % 500 == 0) {
            System.out.println("Server queued " + count + " messages");
        }
    }

    @Override
    public void run() {
        System.out.println("SqsPublisher started");

        while (!Thread.currentThread().isInterrupted()) {
            try {
                List<SendMessageBatchRequestEntry> batch = new ArrayList<>(BATCH_SIZE);
                batch.add(queue.take());
                queue.drainTo(batch, BATCH_SIZE - 1);

                sqsClient.sendMessageBatch(SendMessageBatchRequest.builder()
                        .queueUrl(QUEUE_URL)
                        .entries(batch)
                        .build());
            } catch (SqsException e) {
                System.err.println("Error sending batch to SQS: " + e.awsErrorDetails().errorMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }

        sqsClient.close();
        System.out.println("SqsPublisher stopped");
    }
}
