package org.example;

import org.example.queues.MessageQueue;
import org.example.queues.SentMessageSink;
import org.example.statistics.StatAggregator;
import org.example.chat.MessageGeneratorThread;
import org.example.chat.MessengerThread;
import org.example.network.SessionManager;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

//TIP To <b>Run</b> code, press <shortcut actionId="Run"/> or
// click the <icon src="AllIcons.Actions.Execute"/> icon in the gutter.
public class Main {
    public static void main(String[] args) throws InterruptedException, IOException {
        int initialPhaseMessagesToSend= 32_000;
        int finalPhaseMessagesToSend= 500_000;
        int totalMessengerThreads = 32;

        MessageQueue messageQueue = new MessageQueue();
        MessageGeneratorThread messageGenerator = new MessageGeneratorThread(messageQueue, initialPhaseMessagesToSend, finalPhaseMessagesToSend);
        Thread messageGeneratorThread = new Thread(messageGenerator);
        SentMessageSink sentMessageSink = new SentMessageSink(messageQueue, initialPhaseMessagesToSend + finalPhaseMessagesToSend);
        SessionManager sessionManager = new SessionManager(sentMessageSink);


        MessengerThread messenger = new MessengerThread(messageQueue, sessionManager, sentMessageSink);
        List<Thread> allThreads = new ArrayList<>();
        for (int i = 0; i < totalMessengerThreads; i++) {
            allThreads.add(new Thread(messenger, "messenger-" + i));
        }

        messageGeneratorThread.start();
        for (Thread thread : allThreads) {
            thread.start();
        }
        for (Thread thread : allThreads) {
            thread.join();
        }
        Thread.sleep(60000); // wait for all messages to be received
        System.out.println("All messages sent");
        sentMessageSink.shutdown();
        sessionManager.closeAll();
        StatAggregator statAggregator = new StatAggregator(sentMessageSink);
        statAggregator.writeCSV("results.csv");
    }
}