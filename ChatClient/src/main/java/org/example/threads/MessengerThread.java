package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.model.ChatMessage;
import org.example.model.ChatMessageMetadata;
import org.example.queues.MessageQueue;
import org.example.queues.SentMessageSink;
import org.example.network.SessionManager;

import javax.websocket.*;


public class MessengerThread implements Runnable {
    private final SessionManager sessionManager;
    private final MessageQueue messages;
    private final SentMessageSink sentMessageSink;

    Gson gson =  new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX") // 'X' handles ISO-8601 'Z' or offsets
            .create();;

    public MessengerThread(MessageQueue messages, SessionManager sessionManager, SentMessageSink sentMessageSink) {
        this.messages = messages;
        this.sessionManager = sessionManager;
        this.sentMessageSink = sentMessageSink;
    }

    private void sendMessage(ChatMessageMetadata message) {
        Session session = sessionManager.getSession(message.getRoomId());
        message.messageSent(session);
//        System.out.println("Sending " + message);
        sentMessageSink.messageSent(message); // track sent message, will retry after interval
        sendMessage(message.getChatMessage(), session);
    }

    private void sendMessage(ChatMessage message, Session session) {
        String json = gson.toJson(message);
        if (session != null) {
            session.getAsyncRemote().sendText(json, result -> {
                if (!result.isOK()) {
                    System.err.println("WebSocket error: " + result.getException().toString());
                }
            });
        }
        else  {
            System.err.println("WebSocket error: session is null");
        }
    }

    @Override
    public void run() {
        while (true) {
            ChatMessageMetadata message = messages.take();
            if (message.equals(messages.getPoisonPill())){
                messages.putPoisonPill();
                break;
            }
            sendMessage(message);
        }

    }
}
