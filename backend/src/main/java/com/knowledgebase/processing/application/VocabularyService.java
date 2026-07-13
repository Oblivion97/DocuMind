package com.knowledgebase.processing.application;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Maintains search_vocabulary (Section 7.1) incrementally as documents are processed,
 * so spell correction (Section 7.2 tier 1) always has an up-to-date word list without
 * a separate batch job.
 */
@Service
public class VocabularyService {

    private static final Pattern WORD_PATTERN = Pattern.compile("[a-zA-Z]+");

    private final JdbcTemplate jdbcTemplate;

    public VocabularyService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public void indexText(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        Map<String, Integer> counts = new HashMap<>();
        Matcher matcher = WORD_PATTERN.matcher(text.toLowerCase());
        while (matcher.find()) {
            String word = matcher.group();
            counts.merge(word, 1, Integer::sum);
        }
        for (Map.Entry<String, Integer> entry : counts.entrySet()) {
            jdbcTemplate.update(
                    "INSERT INTO search_vocabulary (word, frequency) VALUES (?, ?) " +
                            "ON CONFLICT (word) DO UPDATE SET frequency = search_vocabulary.frequency + EXCLUDED.frequency",
                    entry.getKey(), entry.getValue()
            );
        }
    }
}
