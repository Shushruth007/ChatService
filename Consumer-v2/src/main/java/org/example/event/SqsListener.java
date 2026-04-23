package org.example.event;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.example.QueueMessage;
import org.example.db.MessageRepository;
import org.example.stats.ConsumerStats;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

public class SqsListener {

    private static final String QUEUE_URL     = System.getenv("CONSUMER_QUEUE_URL");
    private static final int    MAX_IN_FLIGHT = 100;

    private static final AtomicInteger consumedCount = new AtomicInteger(0);

    private final SqsClient sqsClient;
    private final MessageRepository messageRepository;
    private final ExecutorService processorPool;
    private final Semaphore inFlight;
    private final Gson gson = new Gson();
    private volatile boolean running = true;

    public SqsListener(MessageRepository messageRepository,
                       ExecutorService processorPool, SqsClient sqsClient) {
        this.sqsClient         = sqsClient;
        this.messageRepository = messageRepository;
        this.processorPool     = processorPool;
        this.inFlight          = new Semaphore(MAX_IN_FLIGHT);
    }

    public void start() {
        System.out.println("Consumer SqsListener started on: " + QUEUE_URL);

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
                            process(msg);
                            ConsumerStats.get().incrementConsumed();
                        } catch (Exception e) {
                            System.err.println("Failed to process " + msg.messageId()
                                    + ": " + e.getMessage());
                        } finally {
                            inFlight.release();
                        }
                    });
                }

            } catch (SqsException e) {
                ConsumerStats.get().incrementSqsError();
                System.err.println("SQS error: " + e.awsErrorDetails().errorMessage());
                backOff();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                System.err.println("Unexpected error: " + e.getMessage());
                backOff();
            }
        }
    }

    private void process(Message sqsMsg) throws Exception {
        String body = unwrapSnsEnvelope(sqsMsg.body());
        QueueMessage queueMessage = gson.fromJson(body, QueueMessage.class);

        switch (queueMessage.getMessageType()) {
            case TEXT  -> messageRepository.insertMessage(queueMessage);
            case JOIN  -> messageRepository.insertSession(queueMessage);
            case LEAVE -> messageRepository.closeSession(queueMessage);
        }

        // delete only after enqueue to BatchWriter succeeds
        deleteMessage(sqsMsg);
    }

    /** Unwraps the SNS notification envelope added when SQS is an SNS subscription. */
    private String unwrapSnsEnvelope(String body) {
        try {
            JsonObject json = JsonParser.parseString(body).getAsJsonObject();
            if (json.has("Message")) return json.get("Message").getAsString();
        } catch (Exception ignored) {}
        return body;
    }

    private List<Message> poll() {
        return sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(QUEUE_URL)
                .maxNumberOfMessages(10)
                .waitTimeSeconds(20)
                .visibilityTimeout(120)
                .build()).messages();
    }

    private void deleteMessage(Message message) {
        sqsClient.deleteMessage(DeleteMessageRequest.builder()
                .queueUrl(QUEUE_URL)
                .receiptHandle(message.receiptHandle())
                .build());
    }

    private void backOff() {
        try { Thread.sleep(2_000); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    public void stop() { running = false; }
}
