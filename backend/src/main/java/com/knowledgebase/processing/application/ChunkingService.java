package com.knowledgebase.processing.application;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

@Service
public class ChunkingService {

    private static final int TARGET_CHUNK_CHARS = 1000;
    private static final int MIN_CHUNK_CHARS = 200;

    public record TextChunk(int order, String text, int startLine, int endLine) {}

    /** Splits page text into paragraph-aware chunks of roughly TARGET_CHUNK_CHARS, tracking line ranges. */
    public List<TextChunk> chunk(String pageText) {
        List<TextChunk> chunks = new ArrayList<>();
        if (pageText == null || pageText.isBlank()) {
            return chunks;
        }

        String[] lines = pageText.split("\n");
        StringBuilder current = new StringBuilder();
        int startLine = 0;
        int order = 0;

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (current.isEmpty()) {
                startLine = i;
            }
            current.append(line).append('\n');

            if (current.length() >= TARGET_CHUNK_CHARS) {
                chunks.add(new TextChunk(order++, current.toString().strip(), startLine, i));
                current.setLength(0);
            }
        }

        if (!current.isEmpty() && current.toString().strip().length() >= MIN_CHUNK_CHARS) {
            chunks.add(new TextChunk(order, current.toString().strip(), startLine, lines.length - 1));
        } else if (!current.isEmpty() && !chunks.isEmpty()) {
            // fold a short trailing remainder into the previous chunk rather than dropping it
            TextChunk last = chunks.remove(chunks.size() - 1);
            chunks.add(new TextChunk(last.order(), last.text() + " " + current.toString().strip(),
                    last.startLine(), lines.length - 1));
        } else if (!current.isEmpty()) {
            chunks.add(new TextChunk(order, current.toString().strip(), startLine, lines.length - 1));
        }

        return chunks;
    }
}
