package org.example.network;

import javax.websocket.*;
import java.io.IOException;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;

public class SessionPool {

    private final Map<Integer, LinkedBlockingQueue<SessionWrapper>> pool = new HashMap<>();
    private final WebSocketContainer container = ContainerProvider.getWebSocketContainer();
    private final String serverUriTemplate;

    public SessionPool(String serverIp, int sessionsPerRoom, int totalRooms) throws Exception {
        this.serverUriTemplate = "ws://" + serverIp + "/ChatServer-v3/chat/%d";
        for (int roomId = 1; roomId <= totalRooms; roomId++) {
            LinkedBlockingQueue<SessionWrapper> queue = new LinkedBlockingQueue<>();
            for (int i = 0; i < sessionsPerRoom; i++) {
                SessionHandler handler = new SessionHandler();
                Session session = connect(roomId, handler);
                queue.offer(new SessionWrapper(session, handler));
            }
            pool.put(roomId, queue);
        }
        System.out.println("SessionPool: connected " + (sessionsPerRoom * totalRooms) + " sessions");
    }

    public SessionWrapper acquire(int roomId) throws InterruptedException {
        return pool.get(roomId).take();
    }

    public void release(int roomId, SessionWrapper wrapper) {
        pool.get(roomId).offer(wrapper);
    }

    public void closeAll() {
        pool.values().forEach(queue -> queue.forEach(wrapper -> {
            try {
                if (wrapper.getSession().isOpen()) wrapper.getSession().close();
            } catch (IOException ignored) {}
        }));
    }

    private Session connect(int roomId, SessionHandler handler) throws Exception {
        URI uri = URI.create(serverUriTemplate.formatted(roomId));
        ChatClientEndpoint endpoint = new ChatClientEndpoint(handler);
        return container.connectToServer(endpoint, uri);
    }
}
