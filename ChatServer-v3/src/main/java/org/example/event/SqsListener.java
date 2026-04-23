package org.example.event;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.ChatMessage;
import org.example.QueueMessage;
import org.example.chat.ChatRoom;
import org.example.stats.StatsCollector;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class SqsListener implements Runnable {

    private static final String QUEUE_URL      = System.getenv("BROADCAST_QUEUE_URL");
    private static final String SERVER_ID      = System.getenv().getOrDefault("SERVER_ID", "server-default");
    private static final int    WAIT_TIME_SECS = 20;
    private static final int    MAX_MESSAGES   = 10;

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
                StatsCollector.get().incrementSqsError();
                System.err.println("SQS error: " + e.awsErrorDetails().errorMessage());
                backOff();
            } catch (Exception e) {
                StatsCollector.get().incrementSqsError();
                System.err.println("Unexpected SqsListener error: " + e.getMessage());
                backOff();
            }
        }
        sqsClient.close();
        System.out.println("SqsListener stopped");
    }

    private void receiveAndBroadcast() {
        List<Message> messages = sqsClient.receiveMessage(ReceiveMessageRequest.builder()
                .queueUrl(QUEUE_URL)
                .maxNumberOfMessages(MAX_MESSAGES)
                .waitTimeSeconds(WAIT_TIME_SECS)
                .visibilityTimeout(120)
                .build()).messages();

        if (messages.isEmpty()) return;

        List<Message> succeeded = new ArrayList<>();
        for (Message msg : messages) {
            try {
                routeAndBroadcast(msg);
                succeeded.add(msg);
            } catch (Exception e) {
                System.err.println("Failed to process " + msg.messageId() + ": " + e.getMessage());
            }
        }
        deleteBatch(succeeded);
    }

    private void routeAndBroadcast(Message sqsMsg) {
        QueueMessage queueMessage = gson.fromJson(sqsMsg.body(), QueueMessage.class);

        // skip messages that originated on this server — already broadcast directly
        if (SERVER_ID.equals(queueMessage.getServerId())) return;

        int roomId = Integer.parseInt(queueMessage.getRoomId());
        ChatRoom room = rooms.get(roomId);
        if (room == null) {
            System.err.println("No room found for id: " + roomId);
            return;
        }

        ChatMessage chatMessage = queueMessage.toChatMessage();
        room.broadcast(gson.toJson(chatMessage));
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
        try { Thread.sleep(2_000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
