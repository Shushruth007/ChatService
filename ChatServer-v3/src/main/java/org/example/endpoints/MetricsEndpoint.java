package org.example.endpoints;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.db.MetricsRepository;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public class MetricsEndpoint extends HttpServlet {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final MetricsRepository repo = new MetricsRepository();

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws IOException {
        long nowMs    = System.currentTimeMillis();
        long startMs  = parseLong(req.getParameter("startTime"), nowMs - 3_600_000L);
        long endMs    = parseLong(req.getParameter("endTime"),   nowMs);
        int  roomId   = parseInt(req.getParameter("roomId"),  1);
        String userId = req.getParameter("userId") != null ? req.getParameter("userId") : "1";
        int  topN     = parseInt(req.getParameter("topN"),    10);
        int  limit    = parseInt(req.getParameter("limit"),   1000);

        Timestamp start = new Timestamp(startMs);
        Timestamp end   = new Timestamp(endMs);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("generatedAt", Instant.now().toString());
        result.put("timeWindow", Map.of("startMs", startMs, "endMs", endMs));

        try {
            Map<String, Object> core = new LinkedHashMap<>();

            var roomMsgs = repo.roomMessages(roomId, start, end, limit);
            core.put("roomMessages", Map.of(
                    "roomId", roomId, "count", roomMsgs.size(), "messages", roomMsgs));

            var history = repo.userHistory(userId, start, end);
            core.put("userHistory", Map.of(
                    "userId", userId, "count", history.size(), "messages", history));

            core.put("activeUsersInWindow", repo.activeUsersInWindow(start, end));

            var rooms = repo.userRooms(userId);
            core.put("userRooms", Map.of("userId", userId, "rooms", rooms));

            result.put("coreQueries", core);

            Map<String, Object> analytics = new LinkedHashMap<>();
            analytics.put("messagesPerMinute",       repo.messagesPerMinute(start, end));
            analytics.put("mostActiveUsers",          repo.mostActiveUsers(topN));
            analytics.put("mostActiveRooms",          repo.mostActiveRooms(topN));
            analytics.put("userParticipationPatterns", repo.userParticipation(topN));
            result.put("analytics", analytics);

            resp.setContentType("application/json");
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.getWriter().write(GSON.toJson(result));

        } catch (SQLException e) {
            resp.setContentType("application/json");
            resp.setStatus(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            resp.getWriter().write("{\"error\":\"" + e.getMessage().replace("\"", "'") + "\"}");
            System.err.println("MetricsEndpoint DB error: " + e.getMessage());
        }
    }

    private static long parseLong(String v, long def) {
        if (v == null || v.isBlank()) return def;
        try { return Long.parseLong(v); } catch (NumberFormatException e) { return def; }
    }

    private static int parseInt(String v, int def) {
        if (v == null || v.isBlank()) return def;
        try { return Integer.parseInt(v); } catch (NumberFormatException e) { return def; }
    }
}
