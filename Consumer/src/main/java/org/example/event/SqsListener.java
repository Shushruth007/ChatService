package org.example.event;

import com.google.gson.Gson;
import org.example.QueueMessage;
import org.example.db.MessageRepository;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

public class SqsListener {

    private static final String QUEUE_URL     = "https://sqs.us-east-1.amazonaws.com/949744447842/ChatMessageQueue.fifo";
    private static final int    MAX_IN_FLIGHT = 100; // max messages outstanding at once

    private static final AtomicInteger consumedCount = new AtomicInteger();

    private final SqsClient sqsClient;
    private final SnsPublisher snsPublisher;
    private final MessageRepository messageRepository;
    private final ExecutorService processorPool;
    private final Semaphore inFlight;
    private final Gson gson = new Gson();
    private volatile boolean running = true;

    public SqsListener(SnsPublisher snsPublisher, MessageRepository messageRepository,
                       ExecutorService processorPool, SqsClient sqsClient) {
        this.sqsClient         = sqsClient;
        this.snsPublisher      = snsPublisher;
        this.messageRepository = messageRepository;
        this.processorPool     = processorPool;
        this.inFlight          = new Semaphore(MAX_IN_FLIGHT);
    }

    public void start() {
        System.out.println("Starting SQS listener on: " + QUEUE_URL);

        while (running) {
            try {
                List<Message> messages = poll();
                if (messages.isEmpty()) continue;

                int consumed = consumedCount.addAndGet(messages.size());
                if (consumed / 500 > (consumed - messages.size()) / 500) {
                    System.out.println("Consumer consumed " + consumed + " messages");
                }

                for (Message msg : messages) {
                    inFlight.acquire();
                    processorPool.submit(() -> {
                        try {
                            snsPublisher.publish(msg);
                            QueueMessage queueMessage = gson.fromJson(msg.body(), QueueMessage.class);
                            switch (queueMessage.getMessageType()) {
                                case TEXT  -> messageRepository.insertMessage(queueMessage);
                                case JOIN  -> messageRepository.insertSession(queueMessage);
                                case LEAVE -> messageRepository.closeSession(queueMessage);
                            }
                            deleteMessage(msg);
                        } catch (Exception ex) {
                            System.err.println("Failed to process " + msg.messageId() + ": " + ex.getMessage());
                            // not deleted — SQS redelivers after visibility timeout
                        } finally {
                            inFlight.release();
                        }
                    });
                }

            } catch (SqsException e) {
                System.err.println("SQS error: " + e.awsErrorDetails().errorMessage());
                backOff();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                System.err.println("Unexpected error: " + e.getMessage());
                backOff();
            }
        }

        System.out.println("SqsListener stopped");
    }

    private List<Message> poll() {
        return sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(QUEUE_URL)
                .maxNumberOfMessages(10)
                .waitTimeSeconds(20)
                .visibilityTimeout(120)
                .messageAttributeNames("All")
                .build()).messages();
    }

    private void deleteMessage(Message message) {
        sqsClient.deleteMessage(DeleteMessageRequest.builder()
                .queueUrl(QUEUE_URL)
                .receiptHandle(message.receiptHandle())
                .build());
    }

    private void backOff() {
        try { Thread.sleep(2_000); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
    }

    public void stop() {
        running = false;
    }
}
