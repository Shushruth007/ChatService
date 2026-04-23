package org.example.network;

import com.google.gson.Gson;
import org.example.ChatMessage;
import org.example.chat.RetryManager;

public class SessionHandler implements MessageHandler {

    private volatile RetryManager activeRetryManager;
    private final Gson gson = new Gson();

    public void setActiveRetryManager(RetryManager retryManager) {
        this.activeRetryManager = retryManager;
    }

    @Override
    public void onMessage(String json) {
        RetryManager rm = activeRetryManager;
        if (rm == null) return;
        try {
            ChatMessage msg = gson.fromJson(json, ChatMessage.class);
            rm.onAck(msg.getChatId());
        } catch (Exception e) {
            System.err.println("SessionHandler parse error: " + e.getMessage());
        }
    }
}
