package com.sonam.atlas.research.service;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public final class CrawlPolicy {
    private static final Logger log = LoggerFactory.getLogger(CrawlPolicy.class);

    private CrawlPolicy() {
    }

    public static URI normalize(String value) {
        URI uri;
        try {
            uri = new URI(value == null ? "" : value.trim()).normalize();
        } catch (URISyntaxException exception) {
            log.warn("Crawl URL rejected: malformed URL");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid public HTTPS URL");
        }
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || uri.getUserInfo() != null
                || (uri.getPort() != -1 && uri.getPort() != 443) || host.contains(":")
                || host.matches("[0-9.]+") || !host.contains(".") || host.endsWith(".")
                || host.endsWith(".local") || host.endsWith(".localhost") || host.endsWith(".internal")
                || value.length() > 2000) {
            log.warn("Crawl URL rejected: unsupported destination");
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use a public HTTPS hostname on port 443, without credentials");
        }
        String path = uri.getRawPath().isEmpty() ? "/" : uri.getRawPath();
        return URI.create("https://" + host.toLowerCase(Locale.ROOT) + path
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
    }

    public static boolean sameSite(URI seed, URI target) {
        return seed.getHost().equalsIgnoreCase(target.getHost());
    }

    public static boolean allows(String robots, URI uri) {
        List<Rule> rules = new ArrayList<>();
        List<String> agents = new ArrayList<>();
        boolean directivesStarted = false;
        for (String raw : robots.split("\\R")) {
            String line = raw.split("#", 2)[0].trim();
            int colon = line.indexOf(':');
            if (colon < 0) {
                continue;
            }
            String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (key.equals("user-agent")) {
                if (directivesStarted) {
                    agents.clear();
                    directivesStarted = false;
                }
                agents.add(value.toLowerCase(Locale.ROOT));
            } else {
                directivesStarted = true;
                if ((key.equals("allow") || key.equals("disallow")) && !value.isEmpty()
                        && agents.stream().anyMatch(agent -> agent.equals("*") || agent.equals("connectionatlas"))) {
                    rules.add(new Rule(value, key.equals("allow")));
                }
            }
        }
        String path = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        int bestLength = -1;
        boolean allowed = true;
        for (Rule rule : rules) {
            String pattern = rule.path();
            boolean anchored = pattern.endsWith("$");
            if (anchored) {
                pattern = pattern.substring(0, pattern.length() - 1);
            }
            int length = pattern.replace("*", "").length();
            if (matchesPath(pattern, path, anchored)
                    && (length > bestLength || (length == bestLength && rule.allow()))) {
                bestLength = length;
                allowed = rule.allow();
            }
        }
        return allowed;
    }

    private static boolean matchesPath(String pattern, String path, boolean anchored) {
        int patternIndex = 0;
        int pathIndex = 0;
        int lastWildcard = -1;
        int wildcardEnd = 0;
        while (pathIndex < path.length()) {
            if (patternIndex == pattern.length() && !anchored) {
                return true;
            }
            if (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
                lastWildcard = patternIndex++;
                wildcardEnd = pathIndex;
            } else if (patternIndex < pattern.length() && pattern.charAt(patternIndex) == path.charAt(pathIndex)) {
                patternIndex++;
                pathIndex++;
            } else if (lastWildcard >= 0) {
                patternIndex = lastWildcard + 1;
                pathIndex = ++wildcardEnd;
            } else {
                return false;
            }
        }
        while (patternIndex < pattern.length() && pattern.charAt(patternIndex) == '*') {
            patternIndex++;
        }
        return patternIndex == pattern.length();
    }

    private record Rule(String path, boolean allow) {
    }
}
