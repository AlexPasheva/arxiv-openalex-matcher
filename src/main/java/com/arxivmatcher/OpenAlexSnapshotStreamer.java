package com.arxivmatcher;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;

class OpenAlexSnapshotStreamer {

    record FileEntry(String url, long recordCount) {}

    private static final String MANIFEST_URL =
            "https://openalex.s3.amazonaws.com/data/jsonl/works/manifest.json";
    private static final String S3_PREFIX = "s3://openalex/";
    private static final String HTTPS_PREFIX = "https://openalex.s3.amazonaws.com/";

    private final HttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    OpenAlexSnapshotStreamer() {
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(30))
                .version(java.net.http.HttpClient.Version.HTTP_1_1) // separate TCP connection per file
                .build();
    }

    /** Returns all works files from the manifest, sorted oldest-first. */
    List<FileEntry> resolveAllFiles() throws IOException, InterruptedException {
        System.out.println("Fetching OpenAlex works manifest...");
        String body = get(MANIFEST_URL);
        JsonNode manifest = mapper.readTree(body);
        JsonNode files = manifest.get("files");
        if (files == null || files.isEmpty()) {
            throw new IOException("Manifest has no files");
        }
        List<FileEntry> result = new ArrayList<>(files.size());
        long total = 0;
        for (JsonNode f : files) {
            String httpUrl = toHttpUrl(f.get("url").asText());
            long count = f.path("meta").path("record_count").asLong(0);
            result.add(new FileEntry(httpUrl, count));
            total += count;
        }
        System.out.printf("Manifest: %,d files, %,d total works%n", result.size(), total);
        return result;
    }

    /** Returns the HTTP URL for the most recent works file from the manifest. */
    String resolveFirstFileUrl() throws IOException, InterruptedException {
        List<FileEntry> all = resolveAllFiles();
        FileEntry last = all.get(all.size() - 1);
        System.out.printf("Selected file: %s  (%,d records)%n", last.url(), last.recordCount());
        return last.url();
    }

    /** Streams a gzip JSONL file and returns a BufferedReader. Caller must close it. */
    BufferedReader openGzipStream(String httpUrl) throws IOException, InterruptedException {
        System.out.println("Opening S3 stream: " + httpUrl);
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(httpUrl))
                .timeout(Duration.ofSeconds(120))
                .GET()
                .build();
        HttpResponse<java.io.InputStream> resp = http.send(req, HttpResponse.BodyHandlers.ofInputStream());
        if (resp.statusCode() != 200) {
            throw new IOException("HTTP " + resp.statusCode() + " for " + httpUrl);
        }
        return new BufferedReader(
                new InputStreamReader(new GZIPInputStream(resp.body(), 65536), StandardCharsets.UTF_8),
                262144);
    }

    private String get(String url) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .timeout(Duration.ofSeconds(30))
                .GET()
                .build();
        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200) throw new IOException("HTTP " + resp.statusCode() + " for " + url);
        return resp.body();
    }

    static String toHttpUrl(String s3Url) {
        if (s3Url.startsWith(S3_PREFIX)) return HTTPS_PREFIX + s3Url.substring(S3_PREFIX.length());
        return s3Url;
    }
}
