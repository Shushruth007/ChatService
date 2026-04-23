package org.example.db;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

public class MetricsDb {

    private static final String URL  = System.getenv().getOrDefault("DB_URL",  "jdbc:postgresql://localhost:5432/chat");
    private static final String USER = System.getenv().getOrDefault("DB_USER", "postgres");
    private static final String PASS = System.getenv().getOrDefault("DB_PASS", "");

    private static Connection connection;

    private MetricsDb() {}

    public static synchronized Connection get() throws SQLException {
        if (connection == null || connection.isClosed()) {
            try { Class.forName("org.postgresql.Driver"); }
            catch (ClassNotFoundException e) { throw new SQLException("PostgreSQL driver not found", e); }
            connection = DriverManager.getConnection(URL, USER, PASS);
        }
        return connection;
    }
}
