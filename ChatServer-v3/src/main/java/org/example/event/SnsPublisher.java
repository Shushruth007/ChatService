package org.example.event;

import org.example.stats.StatsCollector;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sns.model.SnsException;

import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

public class SnsPublisher implements Runnable {

    private static final String TOPIC_ARN              = System.getenv("SNS_TOPIC_ARN");
    private static final String MESSAGE_GROUP_TEMPLATE = "room-%d";
    private static final int    QUEUE_CAPACITY         = 500_000;

    private static final AtomicInteger publishedCount = new AtomicInteger(0);

    private final SnsClient snsClient = SnsClient.create();
    private final LinkedBlockingQueue<SnsEntry> queue = new LinkedBlockingQueue<>(QUEUE_CAPACITY);

    public void publish(int roomId, String messageBody) {
        try {
            queue.put(new SnsEntry(roomId, messageBody));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void run() {
        System.out.println("SnsPublisher started");
        while (!Thread.currentThread().isInterrupted()) {
            try {
                SnsEntry entry = queue.take();
                snsClient.publish(PublishRequest.builder()
                        .topicArn(TOPIC_ARN)
                        .message(entry.body())
                        .messageGroupId(MESSAGE_GROUP_TEMPLATE.formatted(entry.roomId()))
                        .messageDeduplicationId(UUID.randomUUID().toString())
                        .build());

                StatsCollector.get().incrementSnsPublished();
                int count = publishedCount.incrementAndGet();
                if (count % 500 == 0) System.out.println("SnsPublisher published " + count);

            } catch (SnsException e) {
                StatsCollector.get().incrementSnsError();
                System.err.println("SNS publish error: " + e.awsErrorDetails().errorMessage());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        snsClient.close();
        System.out.println("SnsPublisher stopped");
    }

    private record SnsEntry(int roomId, String body) {}
}
