package org.example.chat;

import org.example.model.User;

import java.util.concurrent.LinkedBlockingQueue;

public class UserPool {

    private final LinkedBlockingQueue<User> pool;

    public UserPool(int size) {
        pool = new LinkedBlockingQueue<>(size);
        for (int i = 1; i <= size; i++) {
            pool.offer(new User(String.valueOf(i), "user" + String.format("%04d", i)));
        }
    }

    public User acquire() throws InterruptedException {
        return pool.take();
    }

    public void release(User user) {
        pool.offer(user);
    }
}
