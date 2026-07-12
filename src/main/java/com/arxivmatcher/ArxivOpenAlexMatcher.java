package com.arxivmatcher;

import com.arxivmatcher.model.ArxivPaper;
import com.arxivmatcher.model.MatchResult;

import java.util.*;

public class ArxivOpenAlexMatcher {

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "reverse".equals(args[0])) {
            OpenAlexArxivMatcher.main(java.util.Arrays.copyOfRange(args, 1, args.length));
            return;
        }

        Map<String, String> flags = parseArgs(args);

        String arxivPath = require(flags, "--arxiv-path");
        String outputJsonl = require(flags, "--output-jsonl");
        int sampleSize = Integer.parseInt(flags.getOrDefault("--sample-size", "5000"));
        String categoryPrefix = flags.get("--category-prefix");
        Integer startYear = flags.containsKey("--start-year") ? Integer.parseInt(flags.get("--start-year")) : null;
        Integer endYear = flags.containsKey("--end-year") ? Integer.parseInt(flags.get("--end-year")) : null;
        long requestDelayMs = Long.parseLong(flags.getOrDefault("--request-delay-ms", "150"));
        long searchDelayMs = Long.parseLong(flags.getOrDefault("--search-delay-ms", "500"));
        String apiKey = flags.get("--api-key");

        System.out.println("arXiv path:    " + arxivPath);
        System.out.println("Output file:   " + outputJsonl);
        System.out.println("Sample size:   " + sampleSize);
        System.out.println("Category:      " + (categoryPrefix != null ? categoryPrefix : "all"));
        System.out.println("Years:         " + (startYear != null ? startYear : "any") + " – " + (endYear != null ? endYear : "any"));
        System.out.println("DOI delay:     " + requestDelayMs + " ms");
        System.out.println("Search delay:  " + searchDelayMs + " ms  (backoff: 30s→60s→120s on 429)");
        System.out.println("API key:       " + (apiKey != null ? "provided" : "none (polite pool)"));
        System.out.println();

        Set<String> done = CheckpointManager.loadDone(outputJsonl);
        if (!done.isEmpty()) {
            System.out.println("Resuming — skipping " + done.size() + " already-processed papers.");
        }

        int remaining = sampleSize - done.size();
        if (remaining <= 0) {
            System.out.println("All " + sampleSize + " papers already processed. Computing stats from checkpoint.");
            // Re-read checkpoint for stats
            printStatsFromFile(outputJsonl, sampleSize);
            return;
        }

        System.out.println("Sampling " + remaining + " papers from arXiv snapshot...");
        ArxivSampler sampler = new ArxivSampler();
        List<ArxivPaper> papers = sampler.sample(arxivPath, remaining, categoryPrefix, startYear, endYear, done);
        System.out.println("Sampled " + papers.size() + " papers. Starting matching...");
        System.out.println();

        OpenAlexClient client = new OpenAlexClient(requestDelayMs, searchDelayMs, apiKey);
        try (CheckpointManager checkpoint = new CheckpointManager(outputJsonl)) {
            Matcher matcher = new Matcher(client, checkpoint, sampleSize);
            List<MatchResult> results = matcher.match(papers);
            new StatsCalculator().print(results, outputJsonl);
        }
    }

    private static void printStatsFromFile(String outputJsonl, int sampleSize) throws Exception {
        Set<String> done = CheckpointManager.loadDone(outputJsonl);
        // Re-read all results for stats — only done if already complete.
        com.fasterxml.jackson.databind.ObjectMapper m = new com.fasterxml.jackson.databind.ObjectMapper();
        List<MatchResult> results = new ArrayList<>();
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(outputJsonl))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank()) continue;
                com.fasterxml.jackson.databind.JsonNode n = m.readTree(line);
                com.arxivmatcher.model.ArxivPaper p = new com.arxivmatcher.model.ArxivPaper(
                        n.path("arxiv_id").asText(null),
                        n.path("arxiv_doi").asText(null),
                        n.path("arxiv_title").asText(null),
                        null
                );
                com.arxivmatcher.model.OpenAlexWork w = null;
                if (!n.path("openalex_id").isNull()) {
                    w = new com.arxivmatcher.model.OpenAlexWork();
                    w.id = n.path("openalex_id").asText(null);
                    w.title = n.path("openalex_title").asText(null);
                }
                String mt = n.path("match_type").asText("NONE");
                com.arxivmatcher.model.MatchType matchType = com.arxivmatcher.model.MatchType.valueOf(mt);
                Double score = n.path("similarity_score").isNull() ? null : n.path("similarity_score").asDouble();
                results.add(new MatchResult(p, w, matchType, score));
            }
        }
        new StatsCalculator().print(results, outputJsonl);
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> flags = new LinkedHashMap<>();
        for (int i = 0; i < args.length - 1; i += 2) {
            flags.put(args[i], args[i + 1]);
        }
        return flags;
    }

    private static String require(Map<String, String> flags, String key) {
        String val = flags.get(key);
        if (val == null) {
            System.err.println("Missing required argument: " + key);
            System.exit(1);
        }
        return val;
    }
}
