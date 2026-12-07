package com.sonam.atlas.web;

import com.sonam.atlas.sharing.dto.SharingRequests.GrantInput;
import com.sonam.atlas.sharing.dto.SharingRequests.GroupInput;
import com.sonam.atlas.sharing.dto.SharingRequests.MemberInput;
import com.sonam.atlas.sharing.service.SharingService;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

@Component
public class SharingHandler {
    private final SharingService sharingService;

    public SharingHandler(SharingService sharingService) {
        this.sharingService = sharingService;
    }

    public Mono<ServerResponse> groups(ServerRequest request) {
        return sharingService.groups().collectList().flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> createGroup(ServerRequest request) {
        return request.bodyToMono(GroupInput.class).flatMap(input -> sharingService.createGroup(input.name()))
                .flatMap(value -> ServerResponse.status(201).bodyValue(value));
    }

    public Mono<ServerResponse> members(ServerRequest request) {
        return sharingService.members(request.pathVariable("id")).collectList().flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> addMember(ServerRequest request) {
        return request.bodyToMono(MemberInput.class).flatMap(input -> sharingService.addMember(request.pathVariable("id"), input.subject()))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> removeMember(ServerRequest request) {
        return sharingService.removeMember(request.pathVariable("id"), request.pathVariable("key"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> grants(ServerRequest request) {
        return sharingService.grants(request.pathVariable("type"), request.pathVariable("id")).collectList()
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> grant(ServerRequest request) {
        return request.bodyToMono(GrantInput.class).flatMap(input -> sharingService.grant(request.pathVariable("type"), request.pathVariable("id"), input))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> revoke(ServerRequest request) {
        return sharingService.revoke(request.pathVariable("type"), request.pathVariable("id"), request.pathVariable("share"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }
}
