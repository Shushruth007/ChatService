package org.example.event;

import com.google.gson.Gson;
import org.example.QueueMessage;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.PublishRequest;
import software.amazon.awssdk.services.sqs.model.Message;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

public class SnsPublisher {
    private static final String TOPIC_ARN = "arn:aws:sns:us-east-1:949744447842:ChatMessageTopic.fifo";
    private static final AtomicInteger publishedCount = new AtomicInteger();

    private final SnsClient snsClient;
    private final Gson gson = new Gson();

    public SnsPublisher() {
        snsClient = SnsClient.create();
    }

    public String publish(Message message) {
        QueueMessage queueMessage = gson.fromJson(message.body(), QueueMessage.class);
        String roomId = queueMessage.getRoomId();

        PublishRequest request = PublishRequest.builder()
                .topicArn(TOPIC_ARN)
                .message(message.body())
                .messageGroupId(roomId)
                .messageDeduplicationId(UUID.randomUUID().toString())
                .build();

        String messageId = snsClient.publish(request).messageId();
        int count = publishedCount.incrementAndGet();
        if (count % 500 == 0) {
            System.out.println("Consumer published " + count + " messages to SNS");
        }
        return messageId;
    }
}
