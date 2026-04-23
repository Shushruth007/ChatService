package org.example.chat;

import org.example.model.ChatMessageMetadata;
import org.example.model.User;
import org.example.network.SessionWrapper;
import org.example.sink.MessageSink;

import java.util.List;

public class UserSession {

    private final User user;
    private final int roomId;
    private final SessionWrapper sessionWrapper;
    private final List<ChatMessageMetadata> messages;
    private final RetryManager retryManager;
    private final MessageSink sink;

    public UserSession(User user, int roomId, SessionWrapper sessionWrapper,
                       List<ChatMessageMetadata> messages, RetryManager retryManager,
                       MessageSink sink) {
        this.user           = user;
        this.roomId         = roomId;
        this.sessionWrapper = sessionWrapper;
        this.messages       = messages;
        this.retryManager   = retryManager;
        this.sink           = sink;
    }

    public User getUser()                             { return user; }
    public int getRoomId()                            { return roomId; }
    public SessionWrapper getSessionWrapper()         { return sessionWrapper; }
    public List<ChatMessageMetadata> getMessages()    { return messages; }
    public RetryManager getRetryManager()             { return retryManager; }
    public MessageSink getSink()                      { return sink; }
}
