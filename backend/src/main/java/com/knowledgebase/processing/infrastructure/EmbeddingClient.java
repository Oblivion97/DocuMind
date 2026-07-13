package com.knowledgebase.processing.infrastructure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

import java.util.List;
import java.util.Map;

@Component
public class EmbeddingClient {

    private record EmbedResponse(List<List<Float>> embeddings) {}

    private final RestTemplate restTemplate = new RestTemplate();
    private final String embedderUrl;

    public EmbeddingClient(@Value("${documind.embedder-url}") String embedderUrl) {
        this.embedderUrl = embedderUrl;
    }

    public List<float[]> embed(List<String> texts) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<Map<String, Object>> request = new HttpEntity<>(Map.of("texts", texts), headers);

        EmbedResponse response = restTemplate.postForObject(embedderUrl, request, EmbedResponse.class);
        if (response == null) {
            throw new IllegalStateException("Embedder returned no response body: " + embedderUrl);
        }

        return response.embeddings().stream()
                .map(vec -> {
                    float[] arr = new float[vec.size()];
                    for (int i = 0; i < vec.size(); i++) {
                        arr[i] = vec.get(i);
                    }
                    return arr;
                })
                .toList();
    }
}
