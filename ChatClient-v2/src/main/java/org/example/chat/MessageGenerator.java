package org.example.chat;

import org.example.ChatMessage;
import org.example.MessageType;
import org.example.model.ChatMessageMetadata;
import org.example.queues.MessageQueue;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Random;

public class MessageGenerator implements Runnable {

    private static final List<String> MESSAGE_POOL = Arrays.asList(
            "Hello everyone!", "How are you?", "What's up?", "Good morning", "Good night",
            "See you later", "Welcome!", "Nice to meet you", "Thanks!", "Sorry",
            "I agree", "I disagree", "LOL", "OMG", "Awesome",
            "Cool", "Great", " Fantastic", "Amazing", "Interesting",
            "Help!", "Question:", "Answer:", "Yes", "No",
            "Maybe", "Sure", "OK", "Bye", "Take care",
            "Hello?", "Anyone here?", "I'm back", "brb", "afk",
            "Working on it", "Done", "Error", "Fix it", "Update",
            "New feature", "Bug", "Issue", "Solved", "Thanks all",
            "Good luck", "Have fun", "Cheers", "Thumbs up", "Party"
    );

    private final Map<Integer, MessageQueue> roomQueues;
    private final int initialPhaseMessages;
    private final int finalPhaseMessages;
    private int messageIdCounter = 1;

    public MessageGenerator(Map<Integer, MessageQueue> roomQueues, int initialPhaseMessages, int finalPhaseMessages) {
        this.roomQueues = roomQueues;
        this.initialPhaseMessages = initialPhaseMessages;
        this.finalPhaseMessages = finalPhaseMessages;
    }

    @Override
    public void run() {
        System.out.println("Starting initial phase at " + java.time.LocalDateTime.now());
        generateMessages(initialPhaseMessages);
        System.out.println("Finished initial phase at " + java.time.LocalDateTime.now());
        System.out.println("Starting final phase at " + java.time.LocalDateTime.now());
        generateMessages(finalPhaseMessages);
        System.out.println("Finished final phase at " + java.time.LocalDateTime.now());
    }

    private void generateMessages(int totalMessages) {
        Random random = new Random();
        int queued = 0;
        while (queued < totalMessages) {
            int userId = random.nextInt(10000) + 1;
            String username = "user" + userId;
            String messageText = MESSAGE_POOL.get(random.nextInt(MESSAGE_POOL.size()));
            int roomId = random.nextInt(roomQueues.size()) + 1;

            if (random.nextDouble() >= 0.9 && queued + 1 < totalMessages) {
                // 10%: LEAVE then JOIN — consumes 2 slots
                roomQueues.get(roomId).queueMessage(buildMessage(userId, username, messageText, MessageType.LEAVE, roomId));
                roomQueues.get(roomId).queueMessage(buildMessage(userId, username, messageText, MessageType.JOIN,  roomId));
                queued += 2;
            } else {
                // 90%: single TEXT — consumes 1 slot
                roomQueues.get(roomId).queueMessage(buildMessage(userId, username, messageText, MessageType.TEXT, roomId));
                queued++;
            }

            if (queued % 50000 == 0) {
                System.out.println("Generated " + queued + " messages so far...");
            }
        }
    }

    private ChatMessageMetadata buildMessage(int userId, String username, String text,
                                             MessageType type, int roomId) {
        long chatId = messageIdCounter++;
        ChatMessage chatMessage = new ChatMessage();
        chatMessage.setChatId(chatId);
        chatMessage.setRoomId(roomId);
        chatMessage.setUserId(String.valueOf(userId));
        chatMessage.setUsername(username);
        chatMessage.setMessage(text);
        chatMessage.setMessageType(type);
        chatMessage.setTimestamp(new Date());
        try {
            chatMessage.setClientIp(InetAddress.getLocalHost().getHostAddress());
        } catch (UnknownHostException e) {
            throw new RuntimeException(e);
        }
        return new ChatMessageMetadata(chatId, chatMessage, roomId);
    }
}
