package com.knowledgebase.chat.api;

import java.util.List;

public record ChatResponse(String answer, List<Citation> citations) {}
