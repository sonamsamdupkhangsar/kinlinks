package com.sonam.atlas.research.service;

import com.sonam.atlas.research.dto.ResearchRequests.CrawlInput;
import com.sonam.atlas.research.dto.ResearchRequests.ExtractInput;
import com.sonam.atlas.research.service.PageFetcher.FetchedPage;
import com.sonam.atlas.sharing.service.AccessService;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class CrawlService {
    private static final Logger log = LoggerFactory.getLogger(CrawlService.class);
    private final PageFetcher pageFetcher;
    private final ResearchService researchService;
    private final AccessService accessService;

    public CrawlService(PageFetcher pageFetcher, ResearchService researchService, AccessService accessService) {
        this.pageFetcher = pageFetcher;
        this.researchService = researchService;
        this.accessService = accessService;
    }

    public Mono<Map<String, Object>> crawl(CrawlInput input) {
        URI seed = CrawlPolicy.normalize(input.url());
        int maxPages = input.maxPages() == null ? 3 : input.maxPages();
        int maxDepth = input.maxDepth() == null ? 1 : input.maxDepth();
        accessService.validate(maxPages >= 1 && maxPages <= 5, "Choose between 1 and 5 pages");
        accessService.validate(maxDepth >= 0 && maxDepth <= 2, "Choose a crawl depth from 0 to 2");
        return accessService.actor().then(Mono.defer(() -> {
            CrawlRun run = new CrawlRun(seed, maxPages, maxDepth);
            run.queue.add(new Visit(seed, 0));
            run.queued.add(seed.toString());
            return pageFetcher.fetch(seed.resolve("/robots.txt"))
                    .flatMap(page -> {
                        if (page.status() == 404) {
                            run.robots = "";
                        } else if (page.status() == 200) {
                            run.robots = page.body();
                        } else {
                            log.warn("Crawl stopped: robots.txt could not be checked");
                            return Mono.error(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Could not check robots.txt; crawl was not started"));
                        }
                        return visitNext(run);
                    })
                    .map(ignored -> Map.<String, Object>of("pages", run.pages, "suggestions", run.suggestions,
                            "limitReached", !run.queue.isEmpty(), "maxPages", maxPages, "maxDepth", maxDepth));
        }));
    }

    private Mono<Boolean> visitNext(CrawlRun run) {
        return Mono.defer(() -> {
            if (run.queue.isEmpty() || run.pages.size() >= run.maxPages) {
                return Mono.just(true);
            }
            Visit visit = run.queue.remove();
            if (!CrawlPolicy.allows(run.robots, visit.uri())) {
                run.pages.add(Map.of("url", visit.uri().toString(), "status", "Skipped: robots.txt disallows this URL"));
                return visitNext(run);
            }
            return Mono.delay(Duration.ofSeconds(1))
                    .then(fetchPage(run, visit.uri(), 0))
                    .flatMap(page -> Mono.fromCallable(() -> parsePage(run, visit, page)).subscribeOn(Schedulers.boundedElastic()))
                    .flatMap(parsed -> {
                        if (parsed.text().isBlank()) {
                            run.pages.add(Map.of("url", parsed.url(), "status", parsed.status()));
                            return Mono.just(true);
                        }
                        return researchService.extract(new ExtractInput(parsed.text(), parsed.url()))
                                .map(suggestions -> {
                                    run.suggestions.addAll(suggestions);
                                    run.pages.add(Map.of("url", parsed.url(), "title", parsed.title(), "status", "Extracted",
                                            "suggestions", suggestions.size(), "textTruncated", parsed.truncated()));
                                    return true;
                                });
                    })
                    .onErrorResume(exception -> {
                        log.warn("Crawl page could not be processed: {}", exception.getClass().getSimpleName());
                        String message = exception instanceof ResponseStatusException status ? status.getReason() : "Page could not be processed";
                        run.pages.add(Map.of("url", visit.uri().toString(), "status", message == null ? "Page failed" : message));
                        return Mono.just(true);
                    })
                    .flatMap(ignored -> visitNext(run));
        });
    }

    private Mono<FetchedPage> fetchPage(CrawlRun run, URI uri, int redirects) {
        if (!CrawlPolicy.sameSite(run.seed, uri) || !CrawlPolicy.allows(run.robots, uri)) {
            log.warn("Crawl redirect rejected: destination outside crawl scope or blocked by robots.txt");
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "Redirect is outside this website or disallowed by robots.txt"));
        }
        return pageFetcher.fetch(uri).flatMap(page -> {
            if (page.status() >= 300 && page.status() < 400) {
                if (redirects >= 3 || page.location().isBlank()) {
                    log.warn("Crawl redirect rejected: redirect limit or missing destination");
                    return Mono.error(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Too many redirects or missing redirect destination"));
                }
                URI target = CrawlPolicy.normalize(uri.resolve(page.location()).toString());
                return fetchPage(run, target, redirects + 1);
            }
            return Mono.just(page);
        });
    }

    private ParsedPage parsePage(CrawlRun run, Visit visit, FetchedPage page) {
        if (page.status() != 200) {
            return new ParsedPage(page.url(), "", "", "Skipped: HTTP " + page.status(), false);
        }
        String contentType = page.contentType().toLowerCase(Locale.ROOT);
        if (!contentType.startsWith("text/html") && !contentType.startsWith("application/xhtml+xml")) {
            return new ParsedPage(page.url(), "", "", "Skipped: response is not HTML", false);
        }
        Document document = Jsoup.parse(page.body(), page.url());
        String directives = page.robots();
        for (Element meta : document.select("meta[name=robots],meta[name=connectionatlas]")) {
            directives += "," + meta.attr("content");
        }
        directives = directives.toLowerCase(Locale.ROOT);
        if (directives.contains("noindex") || directives.contains("none")) {
            return new ParsedPage(page.url(), document.title(), "", "Skipped: page requests no indexing", false);
        }
        document.select("script,style,noscript,template,form,nav,footer,[hidden],[aria-hidden=true]").remove();
        if (visit.depth() < run.maxDepth && !directives.contains("nofollow")) {
            for (Element anchor : document.select("a[href]")) {
                if (run.queued.size() >= 100) {
                    break;
                }
                if (anchor.attr("rel").toLowerCase(Locale.ROOT).contains("nofollow")) {
                    continue;
                }
                URI target;
                try {
                    // Ignore a page-provided <base>; it cannot expand the approved crawl boundary.
                    target = CrawlPolicy.normalize(URI.create(page.url()).resolve(anchor.attr("href")).toString());
                } catch (IllegalArgumentException | ResponseStatusException exception) {
                    continue;
                }
                if (CrawlPolicy.sameSite(run.seed, target) && isUsefulLink(target)
                        && run.queued.add(target.toString())) {
                    run.queue.add(new Visit(target, visit.depth() + 1));
                }
            }
        }
        String text = document.body().text();
        boolean truncated = text.length() > 24000;
        if (truncated) {
            text = text.substring(0, 24000);
        }
        return new ParsedPage(page.url(), document.title(), text, "", truncated);
    }

    private boolean isUsefulLink(URI uri) {
        String path = uri.getPath().toLowerCase(Locale.ROOT);
        return uri.getQuery() == null && !path.matches(".*\\.(pdf|png|jpg|jpeg|gif|svg|zip|mp4|css|js)$")
                && !path.matches(".*/(login|logout|signin|signout|signup|account|cart|checkout)(/.*)?");
    }

    private record Visit(URI uri, int depth) {
    }

    private record ParsedPage(String url, String title, String text, String status, boolean truncated) {
    }

    private static final class CrawlRun {
        private final URI seed;
        private final int maxPages;
        private final int maxDepth;
        private final Queue<Visit> queue = new ArrayDeque<>();
        private final Set<String> queued = new HashSet<>();
        private final List<Map<String, Object>> pages = new ArrayList<>();
        private final List<Map<String, Object>> suggestions = new ArrayList<>();
        private String robots = "";

        private CrawlRun(URI seed, int maxPages, int maxDepth) {
            this.seed = seed;
            this.maxPages = maxPages;
            this.maxDepth = maxDepth;
        }
    }
}
