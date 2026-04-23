package org.example.network;

public interface MessageHandler {
    void onMessage(String json);
    default void onClose() {}
}
