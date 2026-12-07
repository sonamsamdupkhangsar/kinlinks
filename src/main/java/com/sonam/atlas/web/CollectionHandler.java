package com.sonam.atlas.web;

import com.sonam.atlas.collection.dto.CollectionRequests.CollectionInput;
import com.sonam.atlas.collection.dto.CollectionRequests.LevelInput;
import com.sonam.atlas.collection.dto.CollectionRequests.OrderInput;
import com.sonam.atlas.collection.service.CollectionService;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

@Component
public class CollectionHandler {
    private final CollectionService collectionService;

    public CollectionHandler(CollectionService collectionService) {
        this.collectionService = collectionService;
    }

    public Mono<ServerResponse> list(ServerRequest request) {
        return collectionService.list().collectList().flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> create(ServerRequest request) {
        return request.bodyToMono(CollectionInput.class).flatMap(input -> collectionService.create(input.name()))
                .flatMap(value -> ServerResponse.status(201).bodyValue(value));
    }

    public Mono<ServerResponse> rename(ServerRequest request) {
        return request.bodyToMono(CollectionInput.class).flatMap(input -> collectionService.rename(request.pathVariable("id"), input.name()))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> updateLevel(ServerRequest request) {
        return request.bodyToMono(LevelInput.class)
                .flatMap(input -> collectionService.updateLevel(request.pathVariable("id"), input.level()))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> updateOrder(ServerRequest request) {
        return request.bodyToMono(OrderInput.class)
                .flatMap(input -> collectionService.updateOrder(request.pathVariable("id"), input.order()))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> addEntity(ServerRequest request) {
        return collectionService.addEntity(request.pathVariable("id"), request.pathVariable("entityId"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> removeEntity(ServerRequest request) {
        return collectionService.removeEntity(request.pathVariable("id"), request.pathVariable("entityId"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> delete(ServerRequest request) {
        return collectionService.delete(request.pathVariable("id"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }
}
