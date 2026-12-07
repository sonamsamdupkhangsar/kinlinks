package com.sonam.atlas.collection.dto;

public final class CollectionRequests {
    private CollectionRequests() {
    }

    public record LevelInput(Integer level) {
    }

    public record OrderInput(Integer order) {
    }

    public record CollectionInput(String name) {
    }
}
