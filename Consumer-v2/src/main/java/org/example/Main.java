package org.example;

import org.example.db.BatchWriter;
import org.example.db.MessageRepository;
import org.example.event.SqsListener;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Main {

    private static final int CONSUMER_THREADS  = 25;
    private static final int PROCESSOR_THREADS = 100;

    public static void main(String[] args) {
        BatchWriter batchWriter = new BatchWriter();
        Thread batchWriterThread = new Thread(batchWriter, "batch-writer");
        batchWriterThread.setDaemon(false);
        batchWriterThread.start();

        MessageRepository messageRepository = new MessageRepository(batchWriter);
        ExecutorService processorPool = Executors.newFixedThreadPool(PROCESSOR_THREADS);
        SqsClient sqsClient = SqsClient.builder().build();

        for (int i = 0; i < CONSUMER_THREADS; i++) {
            SqsListener listener = new SqsListener(messageRepository, processorPool, sqsClient);
            Thread t = new Thread(listener::start, "consumer-thread-" + i);
            t.setDaemon(false);
            t.start();
        }
    }
}
