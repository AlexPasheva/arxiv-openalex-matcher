package com.arxivmatcher;

import com.arxivmatcher.model.OpenAlexWork;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.text.similarity.JaroWinklerSimilarity;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

class OpenAlexClient {

    static final double TITLE_SIMILARITY_THRESHOLD = 0.85;
    private static final String BASE_URL = "https://api.openalex.org";
    private static final String USER_AGENT = "arxiv-openalex-matcher/1.0 (mailto:alexandra.pasheva@gmail.com)";
    private static final String MAILTO = "alexandra.pasheva@gmail.com";
    private static final int MAX_FUZZY_CANDIDATES = 5;

    private final String apiKey;
    // Backoff sequence (ms) for 429 responses: 30s → 60s → 120s
    private static final long[] BACKOFF_MS = {30_000, 60_000, 120_000};

    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();
    private final JaroWinklerSimilarity jaroWinkler = new JaroWinklerSimilarity();
    private final long doiDelayMs;
    private final long searchDelayMs;
    private long lastDoiRequestAt = 0;
    private long lastSearchRequestAt = 0;

    OpenAlexClient(long doiDelayMs, long searchDelayMs, String apiKey) {
        this.doiDelayMs = doiDelayMs;
        this.searchDelayMs = searchDelayMs;
        this.apiKey = (apiKey != null && !apiKey.isBlank()) ? apiKey : null;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    OpenAlexWork findByDoi(String rawDoi) {
        String doi = normalizeDoi(rawDoi);
        if (doi == null) return null;
        String url = withKey(BASE_URL + "/works/doi:" + URLEncoder.encode(doi, StandardCharsets.UTF_8)
                + "?select=id,title&mailto=" + MAILTO);
        JsonNode body = getJson(url, true);
        if (body == null || !body.has("id")) return null;
        return parseWork(body);
    }

    record FuzzyMatch(OpenAlexWork work, double score) {}

    FuzzyMatch findByTitleFuzzy(String title) {
        if (title == null || title.isBlank()) return null;
        String encoded = URLEncoder.encode(title, StandardCharsets.UTF_8);
        String url = withKey(BASE_URL + "/works?search=" + encoded
                + "&select=id,title&per_page=" + MAX_FUZZY_CANDIDATES + "&mailto=" + MAILTO);
        JsonNode body = getJson(url, false);
        if (body == null || !body.has("results")) return null;

        String normalizedQuery = normalize(title);
        double bestScore = 0;
        OpenAlexWork bestWork = null;

        for (JsonNode item : body.get("results")) {
            OpenAlexWork candidate = parseWork(item);
            if (candidate == null || candidate.title == null) continue;
            double score = jaroWinkler.apply(normalizedQuery, normalize(candidate.title));
            if (score > bestScore) {
                bestScore = score;
                bestWork = candidate;
            }
        }

        if (bestScore >= TITLE_SIMILARITY_THRESHOLD && bestWork != null) {
            return new FuzzyMatch(bestWork, bestScore);
        }
        return null;
    }

    private JsonNode getJson(String url, boolean isDoi) {
        rateLimitFor(isDoi);
        for (int attempt = 0; attempt <= BACKOFF_MS.length; attempt++) {
            try {
                HttpRequest request = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .header("User-Agent", USER_AGENT)
                        .timeout(Duration.ofSeconds(30))
                        .GET()
                        .build();
                HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200) {
                    return mapper.readTree(response.body());
                }
                if (response.statusCode() == 404) {
                    return null;
                }
                if (response.statusCode() == 429) {
                    if (attempt < BACKOFF_MS.length) {
                        long waitMs = retryAfterMs(response).orElse(BACKOFF_MS[attempt]);
                        System.err.printf("429 — backing off %.0fs (attempt %d/%d)%n",
                                waitMs / 1000.0, attempt + 1, BACKOFF_MS.length);
                        Thread.sleep(waitMs);
                        rateLimitFor(isDoi);
                        continue;
                    }
                    System.err.println("429 — gave up after " + BACKOFF_MS.length + " retries, marking NONE");
                    return null;
                }
                System.err.println("API returned " + response.statusCode() + " — skipping");
                return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return null;
            } catch (Exception e) {
                System.err.println("HTTP error: " + e.getMessage());
                return null;
            }
        }
        return null;
    }

    private java.util.OptionalLong retryAfterMs(HttpResponse<?> response) {
        return response.headers().firstValue("Retry-After")
                .flatMap(v -> {
                    try { return java.util.Optional.of(Long.parseLong(v.trim()) * 1000L); }
                    catch (NumberFormatException e) { return java.util.Optional.empty(); }
                })
                .map(java.util.OptionalLong::of)
                .orElse(java.util.OptionalLong.empty());
    }

    private synchronized void rateLimitFor(boolean isDoi) {
        long delay = isDoi ? doiDelayMs : searchDelayMs;
        long last = isDoi ? lastDoiRequestAt : lastSearchRequestAt;
        long elapsed = System.currentTimeMillis() - last;
        if (elapsed < delay) {
            try { Thread.sleep(delay - elapsed); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        long now = System.currentTimeMillis();
        if (isDoi) lastDoiRequestAt = now;
        else lastSearchRequestAt = now;
    }

    private OpenAlexWork parseWork(JsonNode node) {
        if (node == null) return null;
        OpenAlexWork work = new OpenAlexWork();
        work.id = node.has("id") ? node.get("id").asText(null) : null;
        work.title = node.has("title") ? node.get("title").asText(null) : null;
        return work;
    }

    private String withKey(String url) {
        if (apiKey == null) return url;
        return url + (url.contains("?") ? "&" : "?") + "api_key=" + apiKey;
    }

    private String normalizeDoi(String doi) {
        if (doi == null || doi.isBlank()) return null;
        String d = doi.trim();
        for (String prefix : new String[]{"https://doi.org/", "http://doi.org/", "https://dx.doi.org/", "http://dx.doi.org/"}) {
            if (d.startsWith(prefix)) { d = d.substring(prefix.length()); break; }
        }
        return d.isBlank() ? null : d;
    }

    private String normalize(String s) {
        return s.toLowerCase().trim().replaceAll("\\s+", " ");
    }
}
