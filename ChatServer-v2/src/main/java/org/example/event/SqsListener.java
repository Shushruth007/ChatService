package org.example.event;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.ChatMessage;
import org.example.QueueMessage;
import org.example.chat.ChatRoom;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

/**
 * Polls the SQS FIFO queue and broadcasts every received message to all
 * WebSocket sessions in the target room.
 *
 * Each polled batch is processed in parallel (one task per message) and
 * deleted in a single batch call, maximising throughput.
 *
 * Flow:
 *   ChatRoomService.handleMessage()
 *       → ChatRoom.publishMessageToQueue()   (write path)
 *       → SQS FIFO queue
 *       → SqsListener.run()                  (read path)
 *       → ChatRoom.broadcast()
 *       → every open Session in the room
 */
public class SqsListener implements Runnable {

    private static final String QUEUE_URL      = System.getenv("BROADCAST_QUEUE_URL");
    private static final int    WAIT_TIME_SECS = 20;
    private static final int    MAX_MESSAGES   = 10;

    private static final AtomicInteger consumedCount  = new AtomicInteger();
    private static final AtomicInteger publishedCount = new AtomicInteger();

    private final Map<Integer, ChatRoom> rooms;
    private final SqsClient sqsClient;
    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    public SqsListener(Map<Integer, ChatRoom> rooms) {
        this.rooms     = rooms;
        this.sqsClient = SqsClient.create();
    }

    @Override
    public void run() {
        System.out.println("SqsListener started");

        while (!Thread.currentThread().isInterrupted()) {
            try {
                receiveAndBroadcast();
            } catch (SqsException e) {
                System.err.println("SQS error: " + e.awsErrorDetails().errorMessage());
                backOff();
            } catch (Exception e) {
                System.err.println("Unexpected error in SqsListener: " + e.getMessage());
                backOff();
            }
        }

        sqsClient.close();
        System.out.println("SqsListener stopped");
    }

    // ---------------------------------------------------------------------------
    // Private helpers
    // ---------------------------------------------------------------------------

    private void receiveAndBroadcast() {
        List<Message> messages = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(QUEUE_URL)
                .maxNumberOfMessages(MAX_MESSAGES)
                .waitTimeSeconds(WAIT_TIME_SECS)
                .visibilityTimeout(120)
                .messageAttributeNames("All")
                .build()).messages();

        if (messages.isEmpty()) return;

        int consumed = consumedCount.addAndGet(messages.size());
        if (consumed / 500 > (consumed - messages.size()) / 500) {
            System.out.println("SqsListener consumed " + consumed + " messages");
        }

        List<Message> succeeded = new ArrayList<>();
        for (Message msg : messages) {
            try {
                routeAndBroadcast(msg);
                succeeded.add(msg);
            } catch (Exception ex) {
                System.err.println("Failed to process " + msg.messageId() + ": " + ex.getMessage());
            }
        }

        deleteBatch(succeeded);
    }

    private void routeAndBroadcast(Message msg) {
        QueueMessage queueMessage = gson.fromJson(msg.body(), QueueMessage.class);
        int roomId = Integer.parseInt(queueMessage.getRoomId());
        ChatRoom room = rooms.get(roomId);
        if (room == null) {
            System.err.println("No room found for id: " + roomId);
            return;
        }
        ChatMessage chatMessage = queueMessage.toChatMessage();
        room.broadcast(gson.toJson(chatMessage));
        int count = publishedCount.incrementAndGet();
        if (count % 500 == 0) {
            System.out.println("SqsListener published " + count + " messages");
        }
    }

    private void deleteBatch(List<Message> messages) {
        if (messages.isEmpty()) return;
        List<DeleteMessageBatchRequestEntry> entries = new ArrayList<>();
        for (int i = 0; i < messages.size(); i++) {
            entries.add(DeleteMessageBatchRequestEntry.builder()
                    .id(String.valueOf(i))
                    .receiptHandle(messages.get(i).receiptHandle())
                    .build());
        }
        try {
            sqsClient.deleteMessageBatch(DeleteMessageBatchRequest.builder()
                    .queueUrl(QUEUE_URL)
                    .entries(entries)
                    .build());
        } catch (SqsException e) {
            System.err.println("Batch delete failed: " + e.awsErrorDetails().errorMessage());
        }
    }

    private void backOff() {
        try {
            Thread.sleep(2_000);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }
}
