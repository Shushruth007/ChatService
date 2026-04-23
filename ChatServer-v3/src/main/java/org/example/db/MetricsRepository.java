package org.example.db;

import java.sql.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;

public class MetricsRepository {

    // ── Core Query 1: messages for a room in a time range ────────────────────
    public List<Map<String, Object>> roomMessages(int roomId, Timestamp start, Timestamp end, int limit)
            throws SQLException {
        String sql = "SELECT chat_id, user_id, username, message, message_type, timestamp" +
                     " FROM messages" +
                     " WHERE room_id = ? AND timestamp BETWEEN ? AND ?" +
                     " ORDER BY timestamp LIMIT ?";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            ps.setInt(1, roomId);
            ps.setTimestamp(2, start);
            ps.setTimestamp(3, end);
            ps.setInt(4, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rowToMap(rs, "chat_id", "user_id", "username", "message", "message_type", "timestamp"));
            }
        }
        return rows;
    }

    // ── Core Query 2: user message history ───────────────────────────────────
    public List<Map<String, Object>> userHistory(String userId, Timestamp start, Timestamp end)
            throws SQLException {
        String sql = "SELECT chat_id, room_id, message, message_type, timestamp" +
                     " FROM messages" +
                     " WHERE user_id = ?" +
                     (start != null ? " AND timestamp >= ?" : "") +
                     (end   != null ? " AND timestamp <= ?" : "") +
                     " ORDER BY timestamp";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            int idx = 1;
            ps.setString(idx++, userId);
            if (start != null) ps.setTimestamp(idx++, start);
            if (end   != null) ps.setTimestamp(idx,   end);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rowToMap(rs, "chat_id", "room_id", "message", "message_type", "timestamp"));
            }
        }
        return rows;
    }

    // ── Core Query 3: unique active users in a time window ───────────────────
    public long activeUsersInWindow(Timestamp start, Timestamp end) throws SQLException {
        String sql = "SELECT COUNT(DISTINCT user_id)" +
                     " FROM user_sessions" +
                     " WHERE joined_at <= ? AND (left_at IS NULL OR left_at >= ?)";
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            ps.setTimestamp(1, end);
            ps.setTimestamp(2, start);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    // ── Core Query 4: rooms a user participated in ───────────────────────────
    public List<Map<String, Object>> userRooms(String userId) throws SQLException {
        String sql = "SELECT room_id, MAX(COALESCE(left_at, joined_at)) AS last_activity" +
                     " FROM user_sessions WHERE user_id = ?" +
                     " GROUP BY room_id ORDER BY last_activity DESC";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            ps.setString(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rowToMap(rs, "room_id", "last_activity"));
            }
        }
        return rows;
    }

    // ── Analytics 1: messages per minute ─────────────────────────────────────
    public List<Map<String, Object>> messagesPerMinute(Timestamp start, Timestamp end) throws SQLException {
        String sql = "SELECT DATE_TRUNC('minute', timestamp) AS minute, COUNT(*) AS count" +
                     " FROM messages WHERE timestamp BETWEEN ? AND ?" +
                     " GROUP BY minute ORDER BY minute";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            ps.setTimestamp(1, start);
            ps.setTimestamp(2, end);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rowToMap(rs, "minute", "count"));
            }
        }
        return rows;
    }

    // ── Analytics 2: most active users ───────────────────────────────────────
    public List<Map<String, Object>> mostActiveUsers(int topN) throws SQLException {
        String sql = "SELECT user_id, username, COUNT(*) AS message_count" +
                     " FROM messages GROUP BY user_id, username" +
                     " ORDER BY message_count DESC LIMIT ?";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            ps.setInt(1, topN);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rowToMap(rs, "user_id", "username", "message_count"));
            }
        }
        return rows;
    }

    // ── Analytics 3: most active rooms ───────────────────────────────────────
    public List<Map<String, Object>> mostActiveRooms(int topN) throws SQLException {
        String sql = "SELECT room_id, COUNT(*) AS message_count" +
                     " FROM messages GROUP BY room_id" +
                     " ORDER BY message_count DESC LIMIT ?";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            ps.setInt(1, topN);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rowToMap(rs, "room_id", "message_count"));
            }
        }
        return rows;
    }

    // ── Analytics 4: user participation patterns ─────────────────────────────
    public List<Map<String, Object>> userParticipation(int topN) throws SQLException {
        String sql = "SELECT user_id, COUNT(DISTINCT room_id) AS rooms_visited, COUNT(*) AS total_messages" +
                     " FROM messages GROUP BY user_id" +
                     " ORDER BY total_messages DESC LIMIT ?";
        List<Map<String, Object>> rows = new ArrayList<>();
        try (PreparedStatement ps = MetricsDb.get().prepareStatement(sql)) {
            ps.setInt(1, topN);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(rowToMap(rs, "user_id", "rooms_visited", "total_messages"));
            }
        }
        return rows;
    }

    private Map<String, Object> rowToMap(ResultSet rs, String... cols) throws SQLException {
        Map<String, Object> map = new LinkedHashMap<>();
        for (String col : cols) map.put(col, rs.getObject(col));
        return map;
    }
}
