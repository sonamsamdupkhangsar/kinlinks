package com.sonam.atlas.entity.dto;

import java.util.List;
import java.util.Map;

public final class AtlasRequests {
    private AtlasRequests() {
    }

    public record EntityInput(String name, String type, String description, String url, List<String> roles,
                              Integer mapOrder, Integer mapLevel, List<String> mapLabels, List<String> collectionIds) {
        public EntityInput(String name, String type, String description, String url, List<String> roles) {
            this(name, type, description, url, roles, null, null, List.of(), List.of());
        }

        public EntityInput(String name, String type, String description, String url, List<String> roles,
                           Integer mapOrder) {
            this(name, type, description, url, roles, mapOrder, null, List.of(), List.of());
        }

        public EntityInput(String name, String type, String description, String url, List<String> roles,
                           Integer mapOrder, Integer mapLevel) {
            this(name, type, description, url, roles, mapOrder, mapLevel, List.of(), List.of());
        }

        public EntityInput(String name, String type, String description, String url, List<String> roles,
                           Integer mapOrder, Integer mapLevel, List<String> mapLabels) {
            this(name, type, description, url, roles, mapOrder, mapLevel, mapLabels, List.of());
        }

        public EntityInput(String name, String type, String description, String url, List<String> roles,
                           Integer mapOrder, Integer mapLevel, String mapLabel) {
            this(name, type, description, url, roles, mapOrder, mapLevel,
                    mapLabel == null || mapLabel.isBlank() ? List.of() : List.of(mapLabel), List.of());
        }
    }

    public record PhotoInput(String data) {
    }

    public record FieldInput(String name, String type, List<String> choices, Double min, Double max) {
    }

    public record AssessmentInput(Map<String, Object> values, String notes) {
    }

    public record LinkInput(String fromId, String toId, String relation, String sourceUrl,
                            String evidence, String occurred, String toCollectionId, String fromCollectionId,
                            String fromAnchor, String toAnchor) {
        public LinkInput(String fromId, String toId, String relation, String sourceUrl,
                         String evidence, String occurred, String toCollectionId) {
            this(fromId, toId, relation, sourceUrl, evidence, occurred, toCollectionId, null, null, null);
        }

        public LinkInput(String fromId, String toId, String relation, String sourceUrl,
                         String evidence, String occurred, String toCollectionId, String fromCollectionId) {
            this(fromId, toId, relation, sourceUrl, evidence, occurred, toCollectionId, fromCollectionId, null, null);
        }
    }

    public record LinkAnchorInput(String fromAnchor, String toAnchor) {
    }

    public record MapPosition(String entityId, Integer x, Integer y) {
    }

    public record MapPositionsInput(List<MapPosition> positions) {
    }
}
