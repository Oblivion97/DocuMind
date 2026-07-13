package com.knowledgebase.chat.infrastructure;

import com.knowledgebase.config.LlmProperties;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.List;

/**
 * Talks to any OpenAI-compatible chat-completions endpoint — Groq by default, or a
 * local Ollama server via LLM_API_BASE=http://localhost:11434/v1 with no code change.
 */
@Component
public class LlmClient {

    private record Message(String role, String content) {}
    private record ChatRequest(String model, List<Message> messages, double temperature) {}
    private record Choice(Message message) {}
    private record ChatResponse(List<Choice> choices) {}

    private final RestTemplate restTemplate = new RestTemplate();
    private final String apiBase;
    private final String apiKey;
    private final String model;

    public LlmClient(LlmProperties llmProperties) {
        this.apiBase = llmProperties.getApiBase();
        this.apiKey = llmProperties.getApiKey();
        this.model = llmProperties.getModel();
    }

    public String complete(String systemPrompt, String userPrompt) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (apiKey != null && !apiKey.isBlank()) {
            headers.setBearerAuth(apiKey);
        }

        ChatRequest request = new ChatRequest(model, List.of(
                new Message("system", systemPrompt),
                new Message("user", userPrompt)
        ), 0.1);

        HttpEntity<ChatRequest> entity = new HttpEntity<>(request, headers);
        String url = apiBase.endsWith("/") ? apiBase + "chat/completions" : apiBase + "/chat/completions";
        ChatResponse response = restTemplate.postForObject(url, entity, ChatResponse.class);

        if (response == null || response.choices().isEmpty()) {
            throw new IllegalStateException("LLM returned no choices");
        }
        return response.choices().get(0).message().content();
    }
}
