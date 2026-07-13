package com.knowledgebase.chat.api;

import com.knowledgebase.chat.application.ChatService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ChatController {

    private final ChatService chatService;

    public ChatController(ChatService chatService) {
        this.chatService = chatService;
    }

    @PostMapping("/api/v1/chat")
    public ChatResponse chat(@RequestBody ChatRequest request) {
        return chatService.ask(request.question());
    }
}
