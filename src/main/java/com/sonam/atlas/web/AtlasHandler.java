package com.sonam.atlas.web;

import com.sonam.atlas.entity.dto.AtlasRequests.AssessmentInput;
import com.sonam.atlas.entity.dto.AtlasRequests.EntityInput;
import com.sonam.atlas.entity.dto.AtlasRequests.FieldInput;
import com.sonam.atlas.entity.dto.AtlasRequests.LinkInput;
import com.sonam.atlas.entity.dto.AtlasRequests.LinkAnchorInput;
import com.sonam.atlas.entity.dto.AtlasRequests.MapPositionsInput;
import com.sonam.atlas.entity.dto.AtlasRequests.PhotoInput;
import com.sonam.atlas.entity.service.PhotoService;
import com.sonam.atlas.entity.service.AtlasService;
import com.sonam.atlas.research.dto.ResearchRequests.ExtractInput;
import com.sonam.atlas.research.dto.ResearchRequests.ReviewInput;
import com.sonam.atlas.research.service.ResearchService;
import com.sonam.atlas.research.service.CrawlService;
import com.sonam.atlas.research.dto.ResearchRequests.CrawlInput;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import reactor.core.publisher.Mono;

@Component
public class AtlasHandler {
    private final AtlasService atlasService;
    private final ResearchService researchService;
    private final PhotoService photoService;
    private final CrawlService crawlService;

    public AtlasHandler(AtlasService atlasService, ResearchService researchService, PhotoService photoService, CrawlService crawlService) {
        this.atlasService = atlasService;
        this.researchService = researchService;
        this.photoService = photoService;
        this.crawlService = crawlService;
    }

    public Mono<ServerResponse> state(ServerRequest request) {
        return atlasService.snapshot().flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> createEntity(ServerRequest request) {
        return request.bodyToMono(EntityInput.class).flatMap(atlasService::createEntity)
                .flatMap(value -> ServerResponse.status(201).bodyValue(value));
    }

    public Mono<ServerResponse> editEntity(ServerRequest request) {
        return request.bodyToMono(EntityInput.class).flatMap(input -> atlasService.editEntity(request.pathVariable("id"), input))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> savePhoto(ServerRequest request) {
        return request.bodyToMono(PhotoInput.class)
                .flatMap(input -> photoService.save(request.pathVariable("id"), input.data()))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> photo(ServerRequest request) {
        return photoService.load(request.pathVariable("id"))
                .flatMap(bytes -> ServerResponse.ok()
                        .contentType(MediaType.IMAGE_PNG)
                        .header("Cache-Control", "no-store")
                        .bodyValue(bytes));
    }

    public Mono<ServerResponse> photos(ServerRequest request) {
        return photoService.list(request.pathVariable("id")).collectList()
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> galleryPhoto(ServerRequest request) {
        return photoService.loadPhoto(request.pathVariable("id"), request.pathVariable("photoId"))
                .flatMap(bytes -> ServerResponse.ok().contentType(MediaType.IMAGE_PNG)
                        .header("Cache-Control", "no-store").bodyValue(bytes));
    }

    public Mono<ServerResponse> coverPhoto(ServerRequest request) {
        return photoService.cover(request.pathVariable("id"), request.pathVariable("photoId"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> removePhoto(ServerRequest request) {
        return photoService.remove(request.pathVariable("id"), request.pathVariable("photoId"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> createField(ServerRequest request) {
        return request.bodyToMono(FieldInput.class).flatMap(atlasService::createField)
                .flatMap(value -> ServerResponse.status(201).bodyValue(value));
    }

    public Mono<ServerResponse> createLink(ServerRequest request) {
        return request.bodyToMono(LinkInput.class).flatMap(atlasService::createLink)
                .flatMap(value -> ServerResponse.status(201).bodyValue(value));
    }

    public Mono<ServerResponse> deleteLink(ServerRequest request) {
        return atlasService.deleteLink(request.pathVariable("id"))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> updateLinkAnchors(ServerRequest request) {
        return request.bodyToMono(LinkAnchorInput.class)
                .flatMap(input -> atlasService.updateLinkAnchors(request.pathVariable("id"), input.fromAnchor(), input.toAnchor()))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> mapPositions(ServerRequest request) {
        return atlasService.mapPositions().collectList()
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> saveMapPositions(ServerRequest request) {
        return request.bodyToMono(MapPositionsInput.class).flatMap(atlasService::saveMapPositions)
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> resetMapPositions(ServerRequest request) {
        return atlasService.resetMapPositions()
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> assessments(ServerRequest request) {
        return atlasService.assessments(request.pathVariable("id")).collectList()
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> assess(ServerRequest request) {
        return request.bodyToMono(AssessmentInput.class)
                .flatMap(input -> atlasService.assess(request.pathVariable("id"), input))
                .flatMap(value -> ServerResponse.status(201).bodyValue(value));
    }

    public Mono<ServerResponse> crawl(ServerRequest request) {
        return request.bodyToMono(CrawlInput.class).flatMap(crawlService::crawl)
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> extract(ServerRequest request) {
        return request.bodyToMono(ExtractInput.class).flatMap(researchService::extract)
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> review(ServerRequest request) {
        return request.bodyToMono(ReviewInput.class)
                .flatMap(input -> researchService.review(request.pathVariable("id"), input))
                .flatMap(value -> ServerResponse.ok().bodyValue(value));
    }

    public Mono<ServerResponse> health(ServerRequest request) {
        return researchService.health().flatMap(value -> ServerResponse.ok().bodyValue(value));
    }
}
