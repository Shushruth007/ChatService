package org.example;

import org.example.db.BatchWriter;
import org.example.db.MessageRepository;
import org.example.event.SnsPublisher;
import org.example.event.SqsListener;
import software.amazon.awssdk.services.sqs.SqsClient;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class Main {
    private static final int CONSUMER_THREADS  = 25;   // more concurrent polls to saturate high-throughput FIFO
    private static final int PROCESSOR_THREADS = 100;  // I/O-bound SNS publishes — high count is fine

    public static void main(String[] args) {
        BatchWriter batchWriter = new BatchWriter();
        Thread batchWriterThread = new Thread(batchWriter, "batch-writer");
        batchWriterThread.setDaemon(false);
        batchWriterThread.start();

        MessageRepository messageRepository = new MessageRepository(batchWriter);
        SnsPublisher snsPublisher = new SnsPublisher();
        ExecutorService processorPool = Executors.newFixedThreadPool(PROCESSOR_THREADS);
        SqsClient sqsClient = SqsClient.builder().build(); // shared, thread-safe

        for (int i = 0; i < CONSUMER_THREADS; i++) {
            SqsListener sqsListener = new SqsListener(snsPublisher, messageRepository, processorPool, sqsClient);
            Thread thread = new Thread(sqsListener::start, "consumer-thread-" + i);
            thread.setDaemon(false);
            thread.start();
        }
    }
}
