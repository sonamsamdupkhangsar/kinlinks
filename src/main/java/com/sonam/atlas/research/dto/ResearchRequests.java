package com.sonam.atlas.research.dto;

public final class ResearchRequests {
    private ResearchRequests() {
    }

    public record ExtractInput(String text, String sourceUrl) {
    }

    public record CrawlInput(String url, Integer maxPages, Integer maxDepth) {
    }

    public record ReviewInput(String action, String fromId, String toId, String fromType, String toType) {
    }
}
