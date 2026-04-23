package org.example.chat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.example.model.ChatMessageMetadata;
import org.example.queues.MessageQueue;
import org.example.network.SessionManager;

import javax.websocket.Session;
import java.io.IOException;

public class Messenger implements Runnable {
    private final int roomId;
    private final MessageQueue roomQueue;
    private final SessionManager sessionManager;
    private final SentMessageSink sentMessageSink;

    private final Gson gson = new GsonBuilder()
            .setDateFormat("yyyy-MM-dd'T'HH:mm:ssX")
            .create();

    public Messenger(int roomId, MessageQueue roomQueue, SessionManager sessionManager, SentMessageSink sentMessageSink) {
        this.roomId = roomId;
        this.roomQueue = roomQueue;
        this.sessionManager = sessionManager;
        this.sentMessageSink = sentMessageSink;
    }

    @Override
    public void run() {
        while (true) {
            ChatMessageMetadata message = roomQueue.take();
            if (message.equals(roomQueue.getPoisonPill())) {
                // drain any messages that were queued after the poison pill due to a race
                ChatMessageMetadata leftover;
                while ((leftover = roomQueue.poll()) != null) {
                    if (!leftover.equals(roomQueue.getPoisonPill())) {
                        sendMessage(leftover);
                    }
                }
                break;
            }
            sendMessage(message);
        }
    }

    private void sendMessage(ChatMessageMetadata message)  {
        if (message.getState().get() == ChatMessageMetadata.MessageState.SUCCESS) return;

        Session session = sessionManager.getSession(roomId);

        if (session == null || !session.isOpen()) {
            System.err.println("Session null/closed for room " + roomId);
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            message.messageSent(session);
            if (message.getAttempt() == 1) sentMessageSink.messageSent(message);
            sentMessageSink.retryNow(message);
            return;
        }

        message.messageSent(session);
        if (message.getAttempt() == 1) sentMessageSink.messageSent(message);
        try {
            session.getBasicRemote().sendText(gson.toJson(message.getChatMessage()));
            Thread.sleep(2);
        } catch (IOException e) {
            System.err.println("Send failed for room " + roomId + ": " + e.getMessage());
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            sentMessageSink.retryNow(message);
        } catch (InterruptedException e) {
            throw new RuntimeException(e);
        }
    }
}
