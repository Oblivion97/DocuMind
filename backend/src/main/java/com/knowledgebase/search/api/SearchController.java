package com.knowledgebase.search.api;

import com.knowledgebase.common.ApiException;
import com.knowledgebase.search.application.HybridSearchService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
public class SearchController {

    private final HybridSearchService hybridSearchService;

    public SearchController(HybridSearchService hybridSearchService) {
        this.hybridSearchService = hybridSearchService;
    }

    @GetMapping("/api/v1/search")
    public Map<String, Object> search(@RequestParam("q") String query,
                                       @RequestParam(required = false) String module,
                                       @RequestParam(required = false) String category,
                                       @RequestParam(defaultValue = "0") int page,
                                       @RequestParam(defaultValue = "10") int size) {
        if (page < 0 || size < 1 || size > 50) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_PAGINATION",
                    "page must be >= 0 and size must be between 1 and 50");
        }
        List<SearchResult> ranked = hybridSearchService.search(query, module, category, (page + 1) * size);
        int from = Math.min(page * size, ranked.size());
        int to = Math.min(from + size, ranked.size());
        Map<String, Object> body = new HashMap<>();
        body.put("items", ranked.subList(from, to));
        body.put("page", page);
        body.put("size", size);
        return body;
    }
}
