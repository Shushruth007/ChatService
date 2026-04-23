package org.example.statistics;

import org.example.model.ChatMessageMetadata;
import org.example.queues.SentMessageSink;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.util.Collection;

public class StatAggregator {
    public static final String CSV_HEADER = "timestamp, messageType, latency, statusCode, roomId";
    private final SentMessageSink messageSink;

    public StatAggregator(SentMessageSink messageSink) {
        this.messageSink = messageSink;
    }

    /**
     * Utility method to write a line
     */
    protected void writeLine(BufferedWriter writer, String line) throws IOException {
        writer.write(line);
        writer.newLine();
    }

    public void writeCSV(String filename) throws IOException {
        try (BufferedWriter writer = new BufferedWriter(new FileWriter(filename))) {
            writeContent(writer, messageSink);
        }
    }

    protected void writeContent(BufferedWriter writer, SentMessageSink messageSink) throws IOException {

        writeLine(writer, CSV_HEADER);


        // Write successful messages
        for (ChatMessageMetadata messageMetadata : messageSink.getSuccessfulMessages().values()) {
            writeLine(writer, messageMetadata.toCSVRow(200));
        }

        // Write successful messages
        for (ChatMessageMetadata messageMetadata : messageSink.getFailedMessages().values()) {
            writeLine(writer, messageMetadata.toCSVRow(400));
        }
    }

}
