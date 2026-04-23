package org.example.queues;

import org.example.model.ChatMessageMetadata;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;

public class MessageQueue {
    private final BlockingQueue<ChatMessageMetadata> messageBlockingQueue = new ArrayBlockingQueue<>(100);
    private final ChatMessageMetadata poisonPill = new ChatMessageMetadata(-1L, null, -1);

    public void queueMessage(ChatMessageMetadata chatMessageMetadata) {
        try {
            chatMessageMetadata.setInQueue(true);
            messageBlockingQueue.put(chatMessageMetadata);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    public ChatMessageMetadata getPoisonPill() {
        return poisonPill;
    }

    public void putPoisonPill() {
        try {
            messageBlockingQueue.put(poisonPill);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    public ChatMessageMetadata take() {
        try {
            ChatMessageMetadata msg = messageBlockingQueue.take();
            msg.setInQueue(false);
            return msg;
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }

    /** Non-blocking dequeue. Returns null if the queue is empty. */
    public ChatMessageMetadata poll() {
        ChatMessageMetadata msg = messageBlockingQueue.poll();
        if (msg != null) msg.setInQueue(false);
        return msg;
    }

    public void release() {
        messageBlockingQueue.clear();
    }
}
