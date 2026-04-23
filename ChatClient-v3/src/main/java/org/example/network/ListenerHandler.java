package org.example.network;

import com.google.gson.Gson;
import org.example.ChatMessage;
import org.example.chat.ChatListener;

public class ListenerHandler implements MessageHandler {

    private final ChatListener chatListener;
    private final int roomId;
    private final Gson gson = new Gson();

    public ListenerHandler(ChatListener chatListener, int roomId) {
        this.chatListener = chatListener;
        this.roomId       = roomId;
    }

    @Override
    public void onMessage(String json) {
        try {
            ChatMessage msg = gson.fromJson(json, ChatMessage.class);
            chatListener.onMessage(msg.getChatId());
        } catch (Exception e) {
            System.err.println("ListenerHandler parse error: " + e.getMessage());
        }
    }

    @Override
    public void onClose() {
        chatListener.reconnect(roomId);
    }
}
