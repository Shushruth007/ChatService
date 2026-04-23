package org.example.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public class DbConnection {

    private static final String URL  = System.getenv().getOrDefault("DB_URL",  "jdbc:postgresql://localhost:5432/chat");
    private static final String USER = System.getenv().getOrDefault("DB_USER", "postgres");
    private static final String PASS = System.getenv().getOrDefault("DB_PASS", "");

    private static final ThreadLocal<Connection> instance = ThreadLocal.withInitial(() -> {
        try {
            return DriverManager.getConnection(URL, USER, PASS);
        } catch (SQLException e) {
            throw new RuntimeException("Failed to create DB connection for thread " + Thread.currentThread().getName(), e);
        }
    });

    private DbConnection() {}

    public static Connection get() throws SQLException {
        Connection conn = instance.get();
        if (conn.isClosed()) {
            instance.remove();
            conn = instance.get();
        }
        return conn;
    }
}
