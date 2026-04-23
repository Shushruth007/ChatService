package org.example.chat;

import org.example.model.ChatMessage;
import org.example.model.ChatMessageMetadata;
import org.example.queues.MessageQueue;

import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Random;

public class MessageGeneratorThread implements Runnable {

    // Pre‑defined pool of 50 example messages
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
            "Good luck", "Have fun", "Cheers", "👍", "🎉"
    );

    private final MessageQueue generatedMessages;
    private final int initialPhaseMessages;
    private final int finalPhaseMessages;
    int messageIdCounter = 1;

    /**
     * Creates a generator that will produce {@code initialPhaseMessages + finalPhasesMessages} messages.
     *
     * @param initialPhaseMessages number of messages to generate in initial phase.
     * @param finalPhaseMessages number of messages to generate in initial phase                            
     */
    public MessageGeneratorThread(MessageQueue generatedMessages, int initialPhaseMessages, int finalPhaseMessages) {
        this.initialPhaseMessages = initialPhaseMessages;
        this.finalPhaseMessages = finalPhaseMessages;
        // Use a thread‑safe list because the list might be accessed from other threads later
        this.generatedMessages = generatedMessages;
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
        for (int i = 0; i < totalMessages; i++) {
            // 1. Generate random user data
            int userId = random.nextInt(10000) + 1;          // 1 .. 100000
            String username = "user" + userId;

            // 2. Pick a random message from the pool
            String messageText = MESSAGE_POOL.get(random.nextInt(MESSAGE_POOL.size()));

            // 3. Determine message type with given probabilities
            double typeRand = random.nextDouble();
            ChatMessage.MessageType messageType;
            if (typeRand < 0.9) {
                messageType = ChatMessage.MessageType.TEXT;
            } else if (typeRand < 0.95) {
                messageType = ChatMessage.MessageType.JOIN;
            } else {
                messageType = ChatMessage.MessageType.LEAVE;
            }

            long chatId = messageIdCounter++;

            // 4. Timestamp = current time
            Date timestamp = new Date();

            // 5. Build ChatMessage
            ChatMessage chatMessage = new ChatMessage();
            chatMessage.setChatId(chatId);
            chatMessage.setUserId(String.valueOf(userId));   // userId is int, store as String
            chatMessage.setUsername(username);
            chatMessage.setMessage(messageText);
            chatMessage.setMessageType(messageType);
            chatMessage.setTimestamp(timestamp);

            // 6. Random roomId (1..20)
            int roomId = random.nextInt(20) + 1;


            // 8. Create ChatMessageMetadata with a unique ID
            ChatMessageMetadata metadata = new ChatMessageMetadata(chatId, chatMessage, roomId);

            // 9. Store the generated metadata
            generatedMessages.queueMessage(metadata);

            // Optional: print progress every 50,000 messages
            if (i > 0 && i % 50000 == 0) {
                System.out.println("Generated " + i + " messages so far...");
            }
        }
    }
}
