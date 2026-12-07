package com.sonam.atlas.sharing.dto;

public final class SharingRequests {
    private SharingRequests() {
    }

    public record GroupInput(String name) {}
    public record MemberInput(String subject) {}
    public record GrantInput(String granteeType, String grantee, String permission) {}
}
