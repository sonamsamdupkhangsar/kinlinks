package com.sonam.atlas.research.service;

import com.sonam.atlas.research.network.PublicAddressResolverGroup;
import io.netty.channel.ChannelOption;
import java.net.URI;
import java.time.Duration;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

@Service
public class PageFetcher {
    private final WebClient webClient;

    public PageFetcher() {
        HttpClient httpClient = HttpClient.newConnection()
                .resolver(new PublicAddressResolverGroup())
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .responseTimeout(Duration.ofSeconds(12))
                .followRedirect(false);
        this.webClient = WebClient.builder()
                .clientConnector(new ReactorClientHttpConnector(httpClient))
                .defaultHeader("User-Agent", "KinLinks/0.1")
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(1_048_576))
                .build();
    }

    public Mono<FetchedPage> fetch(URI uri) {
        return webClient.get().uri(uri)
                .exchangeToMono(response -> {
                    int status = response.statusCode().value();
                    if (status >= 300 && status < 400) {
                        String location = response.headers().asHttpHeaders().getFirst("Location");
                        return response.releaseBody().thenReturn(new FetchedPage(uri.toString(), status, "", "", location == null ? "" : location, ""));
                    }
                    if (status != 200) {
                        return response.releaseBody().thenReturn(new FetchedPage(uri.toString(), status, "", "", "", ""));
                    }
                    String contentType = response.headers().asHttpHeaders().getFirst("Content-Type");
                    String robots = String.join(",", response.headers().asHttpHeaders().getOrEmpty("X-Robots-Tag"));
                    return response.bodyToMono(String.class).defaultIfEmpty("")
                            .map(body -> new FetchedPage(uri.toString(), status, contentType == null ? "" : contentType, body, "", robots));
                })
                .timeout(Duration.ofSeconds(15))
                .onErrorMap(exception -> new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "Page fetch failed: destination blocked, unavailable, timed out, or response exceeded 1 MiB"));
    }

    public record FetchedPage(String url, int status, String contentType, String body, String location, String robots) {
    }
}
