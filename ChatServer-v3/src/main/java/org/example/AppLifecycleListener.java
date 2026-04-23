package org.example;

import org.example.chat.ChatRoomService;

import javax.servlet.ServletContextEvent;
import javax.servlet.ServletContextListener;

public class AppLifecycleListener implements ServletContextListener {

    @Override
    public void contextInitialized(ServletContextEvent sce) {
        ChatRoomService.init();
        System.out.println("ChatServer-v3 initialised");
    }

    @Override
    public void contextDestroyed(ServletContextEvent sce) {
        ChatRoomService.shutdown();
        System.out.println("ChatServer-v3 shut down");
    }
}
