package org.example.db;

import org.example.QueueMessage;

public class MessageRepository {

    private final BatchWriter batchWriter;

    public MessageRepository(BatchWriter batchWriter) {
        this.batchWriter = batchWriter;
    }

    public void insertMessage(QueueMessage msg) {
        batchWriter.enqueueMessage(msg);
    }

    public void insertSession(QueueMessage msg) {
        batchWriter.enqueueSession(msg);
    }

    public void closeSession(QueueMessage msg) {
        batchWriter.enqueueSession(msg);
    }
}
