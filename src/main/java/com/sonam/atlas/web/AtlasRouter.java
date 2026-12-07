package com.sonam.atlas.web;

import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.reactive.function.server.RouterFunction;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.WebFilter;
import reactor.core.publisher.Mono;

@Configuration
public class AtlasRouter {
    private static final Logger log = LoggerFactory.getLogger(AtlasRouter.class);

    @Bean
    public TransactionalOperator transactionalOperator(ReactiveTransactionManager manager) {
        return TransactionalOperator.create(manager);
    }

    @Bean
    public RouterFunction<ServerResponse> routes(AtlasHandler atlasHandler, SharingHandler sharingHandler, CollectionHandler collectionHandler) {
        return RouterFunctions.route()
                .GET("/api/state", atlasHandler::state)
                .GET("/api/map/positions", atlasHandler::mapPositions)
                .POST("/api/map/positions", atlasHandler::saveMapPositions)
                .POST("/api/map/positions/reset", atlasHandler::resetMapPositions)
                .GET("/api/collections", collectionHandler::list)
                .POST("/api/collections", collectionHandler::create)
                .POST("/api/collections/{id}/rename", collectionHandler::rename)
                .POST("/api/collections/{id}/level", collectionHandler::updateLevel)
                .POST("/api/collections/{id}/order", collectionHandler::updateOrder)
                .POST("/api/collections/{id}/remove", collectionHandler::delete)
                .POST("/api/collections/{id}/entities/{entityId}", collectionHandler::addEntity)
                .POST("/api/collections/{id}/entities/{entityId}/remove", collectionHandler::removeEntity)
                .POST("/api/entities", atlasHandler::createEntity)
                .POST("/api/entities/{id}/edit", atlasHandler::editEntity)
                .GET("/api/groups", sharingHandler::groups)
                .POST("/api/groups", sharingHandler::createGroup)
                .GET("/api/groups/{id}/members", sharingHandler::members)
                .POST("/api/groups/{id}/members", sharingHandler::addMember)
                .POST("/api/groups/{id}/members/{key}/remove", sharingHandler::removeMember)
                .GET("/api/shares/{type}/{id}", sharingHandler::grants)
                .POST("/api/shares/{type}/{id}", sharingHandler::grant)
                .POST("/api/shares/{type}/{id}/{share}/remove", sharingHandler::revoke)
                .POST("/api/entities/{id}/photos", atlasHandler::savePhoto)
                .GET("/api/entities/{id}/photos", atlasHandler::photos)
                .GET("/api/entities/{id}/photos/{photoId}", atlasHandler::galleryPhoto)
                .POST("/api/entities/{id}/photos/{photoId}/cover", atlasHandler::coverPhoto)
                .POST("/api/entities/{id}/photos/{photoId}/remove", atlasHandler::removePhoto)
                .GET("/api/entities/{id}/photo", atlasHandler::photo)
                .POST("/api/fields", atlasHandler::createField)
                .POST("/api/links", atlasHandler::createLink)
                .POST("/api/links/{id}/anchors", atlasHandler::updateLinkAnchors)
                .POST("/api/links/{id}/remove", atlasHandler::deleteLink)
                .GET("/api/entities/{id}/assessments", atlasHandler::assessments)
                .POST("/api/entities/{id}/assessments", atlasHandler::assess)
                .POST("/api/extract", atlasHandler::extract)
                .POST("/api/crawl", atlasHandler::crawl)
                .POST("/api/suggestions/{id}/review", atlasHandler::review)
                .GET("/api/ollama", atlasHandler::health)
                .onError(ResponseStatusException.class, (exception, request) -> {
                    ResponseStatusException status = (ResponseStatusException) exception;
                    return ServerResponse.status(status.getStatusCode())
                            .bodyValue(Map.of("message", status.getReason() == null ? "Request rejected" : status.getReason()));
                })
                .build();
    }

    @Bean
    public WebFilter localAccessFilter() {
        return (exchange, chain) -> {
            String host = exchange.getRequest().getURI().getHost();
            String origin = exchange.getRequest().getHeaders().getOrigin();
            String expected = exchange.getRequest().getURI().getScheme() + "://" + exchange.getRequest().getHeaders().getFirst("Host");
            if (!Set.of("localhost", "127.0.0.1", "[::1]", "::1").contains(host == null ? "" : host)
                    || (origin != null && !origin.equals(expected))) {
                log.warn("Rejected request from an unsupported host or origin");
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return exchange.getResponse().setComplete();
            }
            if (exchange.getRequest().getMethod().name().equals("POST")
                    && !MediaType.APPLICATION_JSON.isCompatibleWith(exchange.getRequest().getHeaders().getContentType() == null
                    ? MediaType.TEXT_PLAIN : exchange.getRequest().getHeaders().getContentType())) {
                exchange.getResponse().setStatusCode(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
                return exchange.getResponse().setComplete();
            }
            exchange.getResponse().getHeaders().set("Cache-Control", "no-store");
            exchange.getResponse().getHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.getResponse().getHeaders().set("Content-Security-Policy", "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
            return chain.filter(exchange);
        };
    }
}
