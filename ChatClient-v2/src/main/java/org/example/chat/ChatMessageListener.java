package org.example.chat;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

public class ChatMessageListener {

    private static final int QUEUE_CAPACITY = 100_000;

    private final Map<Integer, BlockingQueue<String>> roomQueues_Incoming;
    private final AtomicInteger receivedCount = new AtomicInteger();

    public ChatMessageListener(int minRoom, int maxRoom) {
        Map<Integer, BlockingQueue<String>> map = new HashMap<>();
        for (int roomId = minRoom; roomId <= maxRoom; roomId++) {
            map.put(roomId, new ArrayBlockingQueue<>(QUEUE_CAPACITY));
        }
        this.roomQueues_Incoming = Collections.unmodifiableMap(map);
    }

    public void enqueue(int roomId, String json) {
        BlockingQueue<String> queue = roomQueues_Incoming.get(roomId);
        if (queue == null) return;
        try {
            queue.put(json);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        int count = receivedCount.incrementAndGet();
        if (count % 5_000 == 0) {
            System.out.println("ChatMessageListener: received " + count + " messages");
        }
    }

    public Map<Integer, BlockingQueue<String>> getRoomQueues_Incoming() {
        return roomQueues_Incoming;
    }
}
