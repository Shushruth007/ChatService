package org.example;

import org.example.chat.ChatRoomService;

import javax.servlet.ServletContextEvent;
import javax.servlet.ServletContextListener;

public class AppLifecycleListener implements ServletContextListener {

    @Override
    public void contextInitialized(ServletContextEvent sce) {
        // ChatRoomService initializes itself via static block on first use;
        // force that initialization now so it happens at deploy time.
        ChatRoomService.init();
    }

    @Override
    public void contextDestroyed(ServletContextEvent sce) {
        ChatRoomService.shutdown();
    }
}
