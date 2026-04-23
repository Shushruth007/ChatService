package org.example.statistics;

import org.example.model.ChatMessageMetadata;
import org.example.model.ChatMessageMetadata.MessageState;
import org.example.sink.LoadTestSink;

import java.io.BufferedWriter;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

public class StatAggregator {

    private final LoadTestSink sink;
    private long testStartMs;
    private long testEndMs;

    public StatAggregator(LoadTestSink sink) {
        this.sink = sink;
    }

    public long getTestStartMs() { return testStartMs; }
    public long getTestEndMs()   { return testEndMs; }

    public void writeCSV(String filename) throws IOException {
        Collection<ChatMessageMetadata> messages = sink.getAllMessages();

        long testStart = Long.MAX_VALUE;
        long testEnd   = Long.MIN_VALUE;
        long totalRetries = 0;

        for (ChatMessageMetadata meta : messages) {
            if (meta.getSentAt() > 0 && meta.getSentAt() < testStart) testStart = meta.getSentAt();
            if (meta.getAckTime() > 0 && meta.getAckTime() > testEnd)  testEnd   = meta.getAckTime();
            totalRetries += Math.max(0, meta.getAttempt() - 1);
        }

        testStartMs = testStart == Long.MAX_VALUE ? 0 : testStart;
        testEndMs   = testEnd   == Long.MIN_VALUE ? 0 : testEnd;

        long wallClockMs   = (testEnd > testStart) ? testEnd - testStart : 0;
        double wallClockS  = wallClockMs / 1000.0;
        double throughput  = wallClockS > 0 ? messages.size() / wallClockS : 0;

        try (BufferedWriter writer = new BufferedWriter(new FileWriter(filename))) {
            writer.write("# testStartEpochMs=" + testStart
                    + " testEndEpochMs=" + testEnd
                    + " wallClockMs=" + wallClockMs
                    + " throughputMsgPerSec=" + String.format("%.1f", throughput)
                    + " totalRetries=" + totalRetries);
            writer.newLine();
            writer.write("chatId,messageType,roomId,sentAt,latencyMs,status,attempts");
            writer.newLine();

            for (ChatMessageMetadata meta : messages) {
                int  status  = meta.getState().get() == MessageState.SUCCESS ? 200 : 400;
                long latency = meta.getState().get() == MessageState.SUCCESS ? meta.getLatencyMs() : -1;

                writer.write(String.join(",",
                        String.valueOf(meta.getChatId()),
                        meta.getChatMessage().getMessageType().name(),
                        String.valueOf(meta.getChatMessage().getRoomId()),
                        String.valueOf(meta.getSentAt()),
                        String.valueOf(latency),
                        String.valueOf(status),
                        String.valueOf(meta.getAttempt())
                ));
                writer.newLine();
            }
        }

        List<Long> latencies = new ArrayList<>();
        for (ChatMessageMetadata meta : messages) {
            if (meta.getState().get() == MessageState.SUCCESS) {
                latencies.add(meta.getLatencyMs());
            }
        }
        Collections.sort(latencies);

        System.out.println("Results written to " + filename);
        System.out.println("  wall-clock : " + wallClockMs + " ms (" + String.format("%.1f", wallClockS) + " s)");
        System.out.println("  throughput : " + String.format("%.1f", throughput) + " msg/s");
        System.out.println("  total      : " + sink.getTotalRegistered() + " registered, " + sink.getReceivedCount() + " received");
        System.out.println("  retries    : " + totalRetries);
        if (!latencies.isEmpty()) {
            System.out.println("  p50        : " + pct(latencies, 50) + " ms");
            System.out.println("  p95        : " + pct(latencies, 95) + " ms");
            System.out.println("  p99        : " + pct(latencies, 99) + " ms");
        }
    }

    private static long pct(List<Long> sorted, int p) {
        return sorted.get((int) (sorted.size() * p / 100));
    }
}
