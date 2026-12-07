package com.sonam.atlas.entity.service;

import com.sonam.atlas.entity.repository.AtlasRepository;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.time.Instant;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class PhotoService {
    private static final Logger log = LoggerFactory.getLogger(PhotoService.class);
    private static final int MAX_UPLOAD_BYTES = 512 * 1024;
    private final AtlasRepository atlasRepository;
    private final AtlasService atlasService;
    private final TransactionalOperator transactionalOperator;

    public PhotoService(AtlasRepository atlasRepository, AtlasService atlasService, TransactionalOperator transactionalOperator) {
        this.atlasRepository = atlasRepository;
        this.atlasService = atlasService;
        this.transactionalOperator = transactionalOperator;
    }

    public Mono<Map<String, String>> save(String entityId, String data) {
        atlasService.require(data != null && !data.isEmpty(), "Photo data is required");
        atlasService.require(data.length() <= 699052, "Photo upload must be at most 512 KiB after resizing");
        return atlasService.requireEntityEdit(entityId)
                .then(Mono.fromCallable(() -> normalize(data)).subscribeOn(Schedulers.boundedElastic()))
                .flatMap(bytes -> {
                    String photoId = UUID.randomUUID().toString();
                    return atlasRepository.execute("INSERT INTO atlas_entity_photo (id,entity_id,image_bytes,created_at) VALUES (:photo,:entity,:bytes,:created)",
                                    Map.of("photo", photoId, "entity", entityId, "bytes", bytes, "created", Instant.now().toString()))
                            .then(atlasRepository.execute("UPDATE atlas_entity SET cover_photo_id=:photo WHERE id=:entity AND cover_photo_id=''",
                                    Map.of("photo", photoId, "entity", entityId)))
                            .thenReturn(Map.of("id", photoId))
                            .as(transactionalOperator::transactional);
                });
    }

    public Flux<Map<String, Object>> list(String entityId) {
        return atlasService.requireEntity(entityId).thenMany(atlasRepository.query(
                "SELECT p.id,p.created_at,CASE WHEN e.cover_photo_id=p.id THEN TRUE ELSE FALSE END AS is_cover "
                        + "FROM atlas_entity_photo p JOIN atlas_entity e ON e.id=p.entity_id WHERE p.entity_id=:id ORDER BY p.created_at,p.id",
                Map.of("id", entityId)));
    }

    public Mono<byte[]> load(String entityId) {
        return atlasService.requireEntity(entityId).then(readBytes("SELECT p.image_bytes FROM atlas_entity_photo p JOIN atlas_entity e ON e.cover_photo_id=p.id AND e.id=p.entity_id WHERE e.id=:entity",
                Map.of("entity", entityId)));
    }

    public Mono<byte[]> loadPhoto(String entityId, String photoId) {
        return atlasService.requireEntity(entityId).then(readBytes("SELECT image_bytes FROM atlas_entity_photo WHERE entity_id=:entity AND id=:photo",
                Map.of("entity", entityId, "photo", photoId)));
    }

    public Mono<Map<String, String>> cover(String entityId, String photoId) {
        return atlasService.requireEntityEdit(entityId).then(atlasRepository.execute("UPDATE atlas_entity SET cover_photo_id=:photo WHERE id=:entity AND EXISTS "
                        + "(SELECT 1 FROM atlas_entity_photo WHERE id=:photo AND entity_id=:entity)", Map.of("entity", entityId, "photo", photoId)))
                .flatMap(count -> requireUpdatedPhoto(count).thenReturn(Map.of("id", photoId)));
    }

    public Mono<Map<String, String>> remove(String entityId, String photoId) {
        return atlasService.requireEntityEdit(entityId).then(atlasRepository.execute("DELETE FROM atlas_entity_photo WHERE id=:photo AND entity_id=:entity", Map.of("entity", entityId, "photo", photoId)))
                .flatMap(count -> requireUpdatedPhoto(count)
                        .then(atlasRepository.execute("UPDATE atlas_entity SET cover_photo_id=COALESCE((SELECT id FROM atlas_entity_photo "
                                        + "WHERE entity_id=:entity ORDER BY created_at,id FETCH FIRST 1 ROW ONLY),'') WHERE id=:entity AND cover_photo_id=:photo",
                                Map.of("entity", entityId, "photo", photoId))))
                .thenReturn(Map.of("removed", photoId))
                .as(transactionalOperator::transactional);
    }

    private Mono<Void> requireUpdatedPhoto(long count) {
        if (count != 1) {
            log.warn("Requested entity photo was not found");
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found for this entity"));
        }
        return Mono.empty();
    }

    private Mono<byte[]> readBytes(String sql, Map<String, String> parameters) {
        return atlasRepository.query(sql, parameters)
                .next()
                .map(row -> (byte[]) row.get("image_bytes"))
                .switchIfEmpty(Mono.defer(() -> {
                    log.warn("Entity photo was not found");
                    return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND, "Photo not found"));
                }));
    }

    private byte[] normalize(String data) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException exception) {
            log.warn("Invalid photo encoding");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid photo encoding");
        }
        atlasService.require(bytes.length > 0 && bytes.length <= MAX_UPLOAD_BYTES, "Photo must be at most 512 KiB after resizing");
        try (ImageInputStream stream = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(stream);
            atlasService.require(readers.hasNext(), "Choose a valid JPEG or PNG photo");
            ImageReader reader = readers.next();
            try {
                String format = reader.getFormatName();
                atlasService.require("JPEG".equalsIgnoreCase(format) || "PNG".equalsIgnoreCase(format), "Only JPEG and PNG photos are supported");
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                atlasService.require(width > 0 && height > 0 && width <= 4096 && height <= 4096,
                        "Photo dimensions must be no greater than 4096 by 4096");
                BufferedImage source = reader.read(0);
                double scale = Math.min(1.0, 1024.0 / Math.max(width, height));
                BufferedImage image = new BufferedImage(Math.max(1, (int) (width * scale)),
                        Math.max(1, (int) (height * scale)), BufferedImage.TYPE_INT_ARGB);
                Graphics2D graphics = image.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    graphics.drawImage(source, 0, 0, image.getWidth(), image.getHeight(), null);
                } finally {
                    graphics.dispose();
                }
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                ImageIO.write(image, "png", output);
                atlasService.require(output.size() <= 2097152, "Normalized photo is too large");
                return output.toByteArray();
            } finally {
                reader.dispose();
            }
        } catch (IOException exception) {
            log.warn("Photo could not be decoded");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Photo could not be decoded");
        }
    }
}
