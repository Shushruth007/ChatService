package org.example.model;

public class User {
    private final String userId;
    private final String username;

    public User(String userId, String username) {
        this.userId   = userId;
        this.username = username;
    }

    public String getUserId()   { return userId; }
    public String getUsername() { return username; }
}
