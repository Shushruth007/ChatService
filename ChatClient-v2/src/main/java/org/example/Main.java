package org.example;

import org.example.queues.MessageQueue;
import org.example.chat.SentMessageSink;
import org.example.statistics.StatAggregator;
import org.example.chat.MessageGenerator;
import org.example.chat.Messenger;
import org.example.chat.ChatMessageListener;
import org.example.network.SessionManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Main {
    private static final int TOTAL_ROOMS = 20;

    public static void main(String[] args) throws InterruptedException, IOException {
        String serverIp = "cs6650-chat-alb-2106516616.us-east-1.elb.amazonaws.com/";

        int initialPhaseMessagesToSend = 32_000;
        int finalPhaseMessagesToSend   = 500_000;

        // One queue per room — guarantees per-room ordering
        Map<Integer, MessageQueue> roomQueues = new HashMap<>();
        for (int roomId = 1; roomId <= TOTAL_ROOMS; roomId++) {
            roomQueues.put(roomId, new MessageQueue());
        }

        ChatMessageListener chatMessageListener = new ChatMessageListener(1, TOTAL_ROOMS);
        SentMessageSink sentMessageSink = new SentMessageSink(roomQueues, initialPhaseMessagesToSend + finalPhaseMessagesToSend, chatMessageListener);
        SessionManager sessionManager = new SessionManager(chatMessageListener, serverIp);

        MessageGenerator messageGenerator = new MessageGenerator(
                roomQueues, initialPhaseMessagesToSend, finalPhaseMessagesToSend);
        Thread messageGeneratorThread = new Thread(messageGenerator);

        // One messenger thread per room
        List<Thread> allThreads = new ArrayList<>();
        for (int roomId = 1; roomId <= TOTAL_ROOMS; roomId++) {
            Messenger messenger = new Messenger(roomId, roomQueues.get(roomId), sessionManager, sentMessageSink);
            allThreads.add(new Thread(messenger, "messenger-room-" + roomId));
        }

        messageGeneratorThread.start();
        for (Thread thread : allThreads) {
            thread.start();
        }
        messageGeneratorThread.join();
        for (Thread thread : allThreads) {
            thread.join();
        }
        System.out.println("All messages sent");
        sentMessageSink.shutdown();
        sessionManager.closeAll();
        StatAggregator statAggregator = new StatAggregator(sentMessageSink);
        statAggregator.writeCSV("results.csv");
        System.exit(0); // Tyrus non-daemon threads keep JVM alive without this
    }
}
