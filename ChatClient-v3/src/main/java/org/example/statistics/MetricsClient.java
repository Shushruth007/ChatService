package org.example.statistics;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

public class MetricsClient {

    private final String serverIp;

    public MetricsClient(String serverIp) {
        this.serverIp = serverIp;
    }

    public void fetchAndLog(long startMs, long endMs) {
        String urlStr = "http://" + serverIp + "/ChatServer-v3/metrics"
                + "?startTime=" + startMs
                + "&endTime="   + endMs
                + "&topN=10"
                + "&limit=20";   // cap sample rows to keep log readable

        System.out.println("\n=== METRICS API RESPONSE ===");
        System.out.println("GET " + urlStr);
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(10_000);
            conn.setReadTimeout(30_000);

            int status = conn.getResponseCode();
            InputStream is = status < 400 ? conn.getInputStream() : conn.getErrorStream();
            String body = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            is.close();
            conn.disconnect();

            System.out.println("HTTP " + status);
            System.out.println(body);
        } catch (Exception e) {
            System.err.println("MetricsClient failed: " + e.getMessage());
        }
        System.out.println("=== END METRICS ===\n");
    }
}
