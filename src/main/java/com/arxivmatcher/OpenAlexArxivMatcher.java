package com.arxivmatcher;

import com.arxivmatcher.model.ArxivPaper;
import com.arxivmatcher.model.OpenAlexSnapshotWork;
import com.arxivmatcher.model.SnapshotLocation;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.text.similarity.JaroWinklerSimilarity;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

class OpenAlexArxivMatcher {

    private static final String ARXIV_SOURCE_ID = "https://openalex.org/S4306400194";
    private static final Pattern ARXIV_URL_PATTERN =
            Pattern.compile("arxiv\\.org/abs/([^\\s?#/]+(?:/[^\\s?#/v]+)?)", Pattern.CASE_INSENSITIVE);
    private static final double TITLE_THRESHOLD = 0.85;

    private final ArxivIndex index;
    private final OpenAlexSnapshotStreamer streamer;
    private final ObjectMapper mapper = new ObjectMapper();
    private final JaroWinklerSimilarity jaroWinkler = new JaroWinklerSimilarity();

    // for API fuzzy (optional)
    private final OpenAlexClient apiClient;
    private final boolean fuzzyEnabled;

    OpenAlexArxivMatcher(ArxivIndex index, OpenAlexSnapshotStreamer streamer,
                         OpenAlexClient apiClient, boolean fuzzyEnabled) {
        this.index = index;
        this.streamer = streamer;
        this.apiClient = apiClient;
        this.fuzzyEnabled = fuzzyEnabled;
    }

    void run(String openAlexFileUrl, String outputJsonl, int maxWorks) throws Exception {
        long skipCount = countExistingLines(outputJsonl);
        if (skipCount > 0) {
            System.out.printf("Resuming — skipping %,d already-processed works.%n", skipCount);
        }

        long arxivId = 0, doi = 0, fuzzy = 0, none = 0, processed = 0;
        long startMs = System.currentTimeMillis();

        try (BufferedReader s3 = streamer.openGzipStream(openAlexFileUrl);
             BufferedWriter out = new BufferedWriter(new FileWriter(outputJsonl, true))) {

            // skip already-done records
            for (long i = 0; i < skipCount; i++) {
                if (s3.readLine() == null) break;
            }

            String line;
            while ((line = s3.readLine()) != null && processed < maxWorks) {
                if (line.isBlank()) continue;
                OpenAlexSnapshotWork work;
                try {
                    work = mapper.readValue(line, OpenAlexSnapshotWork.class);
                } catch (Exception e) {
                    continue;
                }

                MatchOutcome outcome = matchWork(work);
                writeResult(out, work, outcome);
                out.flush();

                processed++;
                switch (outcome.type) {
                    case "ARXIV_ID" -> arxivId++;
                    case "DOI" -> doi++;
                    case "FUZZY_TITLE" -> fuzzy++;
                    default -> none++;
                }

                if (processed % 10_000 == 0 || processed == maxWorks) {
                    long elapsed = System.currentTimeMillis() - startMs;
                    String eta = etaString(elapsed, processed, maxWorks);
                    System.out.printf("[%,d/%,d] ArxivID: %,d | DOI: %,d | Fuzzy: %,d | None: %,d | ETA: %s%n",
                            processed, maxWorks, arxivId, doi, fuzzy, none, eta);
                }
            }
        }

        System.out.println();
        System.out.println("=== OpenAlex → arXiv Results ===");
        System.out.printf("Matched by arXiv location: %,6d  (%s)%n", arxivId, pct(arxivId, processed));
        System.out.printf("Matched by DOI:            %,6d  (%s)%n", doi, pct(doi, processed));
        if (fuzzyEnabled) {
            System.out.printf("Matched by fuzzy title:    %,6d  (%s)%n", fuzzy, pct(fuzzy, processed));
        }
        System.out.printf("No arXiv match:            %,6d  (%s)%n", none, pct(none, processed));
        System.out.printf("Total with arXiv:          %,6d  (%s)%n", arxivId + doi + fuzzy,
                pct(arxivId + doi + fuzzy, processed));
        System.out.println("Output: " + outputJsonl);
    }

    private record MatchOutcome(String type, String arxivId, String arxivTitle, String arxivDoi, Double score) {}

    private MatchOutcome matchWork(OpenAlexSnapshotWork work) {
        // Phase 1: arXiv ID from locations
        String extractedId = extractArxivId(work);
        if (extractedId != null) {
            ArxivPaper p = index.lookupById(extractedId);
            if (p != null) {
                return new MatchOutcome("ARXIV_ID", extractedId, p.title, p.doi, null);
            }
        }

        // Phase 2: DOI match
        String rawDoi = normalizeDoi(work.doi);
        if (rawDoi != null) {
            ArxivPaper p = index.lookupByDoi(rawDoi);
            if (p != null) return new MatchOutcome("DOI", p.arxivId, p.title, p.doi, null);
        }

        // Phase 3: fuzzy via API (only if enabled)
        if (fuzzyEnabled && work.title != null && apiClient != null) {
            var fuzzyResult = apiClient.findByTitleFuzzy(work.title);
            if (fuzzyResult != null) {
                // The result is an OpenAlex work — extract its arXiv ID
                String fId = extractArxivIdFromOpenAlexId(fuzzyResult.work().id);
                return new MatchOutcome("FUZZY_TITLE", fId, fuzzyResult.work().title, null, fuzzyResult.score());
            }
        }

        return new MatchOutcome("NONE", null, null, null, null);
    }

    private String extractArxivId(OpenAlexSnapshotWork work) {
        if (work.locations == null) return null;
        for (SnapshotLocation loc : work.locations) {
            // Method 1: location with arXiv source and OAI id
            if (loc.source != null && ARXIV_SOURCE_ID.equals(loc.source.id)) {
                String locId = loc.id != null ? loc.id : "";
                if (locId.contains("oai:arXiv.org:")) {
                    String id = locId.split("oai:arXiv.org:")[1].replaceAll("v\\d+$", "");
                    if (!id.isBlank()) return id;
                }
                // Method 2: arXiv source but id not OAI — try URL
                String url = loc.landingPageUrl != null ? loc.landingPageUrl : "";
                Matcher m = ARXIV_URL_PATTERN.matcher(url);
                if (m.find()) return m.group(1).replaceAll("v\\d+$", "");
            }
        }
        // Method 3: any location URL containing arxiv.org/abs
        for (SnapshotLocation loc : work.locations) {
            String url = loc.landingPageUrl != null ? loc.landingPageUrl : "";
            Matcher m = ARXIV_URL_PATTERN.matcher(url);
            if (m.find()) return m.group(1).replaceAll("v\\d+$", "");
        }
        // Method 4: DOI prefix
        if (work.doi != null) {
            String doi = work.doi.toLowerCase();
            for (String prefix : new String[]{"https://doi.org/10.48550/arxiv.", "http://doi.org/10.48550/arxiv.", "10.48550/arxiv."}) {
                if (doi.contains(prefix)) return work.doi.substring(doi.indexOf(prefix) + prefix.length());
            }
        }
        return null;
    }

    private String normalizeDoi(String doi) {
        return ArxivIndex.normalizeDoi(doi);
    }

    /** Extracts and normalizes the top-level DOI from a raw JSONL line without full JSON parsing. */
    private String extractDoiRaw(String line) {
        int idx = line.indexOf("\"doi\":\"");
        if (idx < 0) return null;
        int start = idx + 7;
        int end = line.indexOf('"', start);
        if (end <= start) return null;
        return ArxivIndex.normalizeDoi(line.substring(start, end));
    }

    private String extractArxivIdFromOpenAlexId(String openAlexId) {
        // OpenAlex IDs don't directly have arXiv IDs — return null
        return null;
    }

    private void writeResult(BufferedWriter out, OpenAlexSnapshotWork work, MatchOutcome outcome) throws IOException {
        ObjectNode node = mapper.createObjectNode();
        node.put("openalex_id", work.id);
        node.put("openalex_title", work.title);
        node.put("openalex_doi", normalizeDoi(work.doi));
        node.put("arxiv_id", outcome.arxivId());
        node.put("arxiv_title", outcome.arxivTitle());
        node.put("arxiv_doi", outcome.arxivDoi());
        node.put("match_type", outcome.type());
        if (outcome.score() != null) node.put("similarity_score", outcome.score());
        else node.putNull("similarity_score");
        out.write(mapper.writeValueAsString(node));
        out.newLine();
    }

    private long countExistingLines(String path) throws IOException {
        Path p = Path.of(path);
        if (!Files.exists(p)) return 0;
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            long count = 0;
            while (r.readLine() != null) count++;
            return count;
        }
    }

    private String etaString(long elapsedMs, long done, long total) {
        if (done == 0) return "?";
        long remaining = (long) ((double) elapsedMs / done * (total - done));
        long s = remaining / 1000;
        long h = s / 3600, m = (s % 3600) / 60;
        if (h > 0) return String.format("%dh %02dm", h, m);
        if (m > 0) return String.format("%dm %02ds", m, s % 60);
        return String.format("%ds", s);
    }

    private String pct(long part, long total) {
        if (total == 0) return "n/a";
        return String.format("%.1f%%", 100.0 * part / total);
    }

    // ── all-files coverage mode ────────────────────────────────────────────────

    /**
     * Streams ALL OpenAlex S3 files in parallel and tracks how many local arXiv papers
     * are covered. Writes only matched works to outputJsonl. Checkpoint: a .done file
     * listing fully-processed file URLs — safe to resume after any interruption.
     */
    void runAll(List<OpenAlexSnapshotStreamer.FileEntry> files, String outputJsonl,
                long maxWorks, int parallelism) throws Exception {
        String donePath       = outputJsonl + ".done";
        String inProgressPath = outputJsonl + ".inprogress";

        Set<String> doneUrls = loadDoneUrls(donePath);
        // Per-file skip counts for partially-processed files from a previous interrupted run
        Map<String, Long> resumeSkip = loadInProgress(inProgressPath);

        // Thread-safe set; pre-load from any existing output so we don't write duplicates
        Set<String> foundArxivIds = ConcurrentHashMap.newKeySet(4_000_000);
        if (!doneUrls.isEmpty() || !resumeSkip.isEmpty() || Files.exists(Path.of(outputJsonl))) {
            System.out.print("Loading already-found arXiv IDs from output... ");
            loadFoundArxivIds(outputJsonl, foundArxivIds);
            System.out.printf("%,d loaded.%n", foundArxivIds.size());
        }

        List<OpenAlexSnapshotStreamer.FileEntry> pending = files.stream()
                .filter(f -> !doneUrls.contains(f.url()))
                .collect(Collectors.toList());

        long pendingCapacity = pending.stream().mapToLong(OpenAlexSnapshotStreamer.FileEntry::recordCount).sum();
        long limit = maxWorks > 0 ? maxWorks : Long.MAX_VALUE;
        long totalArxiv = index.arxivIds.size();

        System.out.printf("arXiv papers in local index: %,d%n", totalArxiv);
        System.out.printf("Files pending: %,d / %,d  |  parallelism: %d%n",
                pending.size(), files.size(), parallelism);
        if (!resumeSkip.isEmpty())
            System.out.printf("Mid-file resume: %,d files will skip ahead%n", resumeSkip.size());
        System.out.println();

        AtomicLong arxivIdCount   = new AtomicLong();
        AtomicLong doiCount       = new AtomicLong();
        AtomicLong totalProcessed = new AtomicLong();
        AtomicInteger filesDone   = new AtomicInteger(doneUrls.size());
        AtomicBoolean limitHit    = new AtomicBoolean(false);
        long startMs = System.currentTimeMillis();
        int totalFiles = files.size();

        // Live per-file record counters for the .inprogress checkpoint
        ConcurrentHashMap<String, AtomicLong> liveProgress = new ConcurrentHashMap<>();

        BlockingQueue<OpenAlexSnapshotStreamer.FileEntry> queue = new LinkedBlockingQueue<>(pending);

        try (BufferedWriter out = new BufferedWriter(new FileWriter(outputJsonl, true))) {
            Object writeLock = new Object();

            ExecutorService pool = Executors.newFixedThreadPool(parallelism);
            List<Future<?>> futures = new ArrayList<>();

            for (int t = 0; t < parallelism; t++) {
                futures.add(pool.submit(() -> {
                    OpenAlexSnapshotStreamer.FileEntry file;
                    while (!limitHit.get() && (file = queue.poll()) != null) {
                        long skip = resumeSkip.getOrDefault(file.url(), 0L);
                        AtomicLong fileCounter = new AtomicLong(skip);
                        liveProgress.put(file.url(), fileCounter);

                        try (BufferedReader s3 = streamer.openGzipStream(file.url())) {
                            // Skip records already processed in a previous partial run
                            for (long i = 0; i < skip; i++) {
                                if (s3.readLine() == null) break;
                            }

                            String line;
                            while (!limitHit.get() && (line = s3.readLine()) != null) {
                                if (line.isBlank()) continue;

                                fileCounter.incrementAndGet();
                                long done = totalProcessed.incrementAndGet();
                                if (done >= limit) limitHit.set(true);

                                // Fast pre-filter before JSON parse — covers all four match paths:
                                // arXiv source ID, arXiv self-DOI, landing URL, journal DOI index
                                boolean candidate = line.contains("S4306400194")
                                        || line.contains("10.48550/arxiv")
                                        || line.contains("10.48550/arXiv")
                                        || line.contains("arxiv.org/abs/")
                                        || index.byDoi.containsKey(extractDoiRaw(line));

                                if (candidate) {
                                    OpenAlexSnapshotWork work;
                                    try { work = mapper.readValue(line, OpenAlexSnapshotWork.class); }
                                    catch (Exception e) { work = null; }

                                    if (work != null) {
                                        MatchOutcome outcome = matchWork(work);
                                        if (outcome.arxivId() != null && foundArxivIds.add(outcome.arxivId())) {
                                            if ("ARXIV_ID".equals(outcome.type())) arxivIdCount.incrementAndGet();
                                            else doiCount.incrementAndGet();
                                            synchronized (writeLock) {
                                                try { writeResult(out, work, outcome); out.flush(); }
                                                catch (IOException ex) { throw new RuntimeException(ex); }
                                            }
                                        }
                                    }
                                }

                                if (done % 500_000 == 0) {
                                    long elapsed = System.currentTimeMillis() - startMs;
                                    double rate = done * 1000.0 / elapsed;
                                    long covered = foundArxivIds.size();
                                    System.out.printf("[%,d/%,d | %d/%d files] Found: %,d / %,d arXiv (%.2f%%) | %.0f/s | ETA: %s%n",
                                            done, pendingCapacity, filesDone.get(), totalFiles,
                                            covered, totalArxiv, 100.0 * covered / totalArxiv,
                                            rate, etaString(elapsed, done, pendingCapacity));
                                    synchronized (writeLock) {
                                        try { saveInProgress(inProgressPath, liveProgress); }
                                        catch (IOException ex) { System.err.println("inprogress save failed: " + ex.getMessage()); }
                                    }
                                }
                            }
                        } catch (Exception e) {
                            System.err.printf("Error on %s: %s — will retry on resume%n",
                                    file.url(), e.getMessage());
                            // Save current position so resume can skip ahead on retry
                            synchronized (writeLock) {
                                try { saveInProgress(inProgressPath, liveProgress); }
                                catch (IOException ignored) {}
                            }
                            continue; // file NOT added to .done; resume will retry from saved offset
                        }

                        // File fully done — remove from liveProgress, record in .done
                        liveProgress.remove(file.url());
                        int fc = filesDone.incrementAndGet();
                        synchronized (writeLock) {
                            try {
                                appendDoneUrl(donePath, file.url());
                                saveInProgress(inProgressPath, liveProgress);
                            } catch (IOException ex) {
                                System.err.println("checkpoint write failed: " + ex.getMessage());
                            }
                        }
                        if (fc % 50 == 0) {
                            System.out.printf("[%,d/%,d files done]%n", fc, totalFiles);
                        }
                    }
                    return null;
                }));
            }

            pool.shutdown();
            pool.awaitTermination(30, TimeUnit.DAYS);
        }

        long covered = foundArxivIds.size();
        System.out.println();
        System.out.println("=== arXiv Coverage Results ===");
        System.out.printf("OpenAlex works processed:    %,d%n", totalProcessed.get());
        System.out.printf("arXiv papers in local index: %,d%n", totalArxiv);
        System.out.printf("Found in OpenAlex:           %,d  (%.2f%%)%n",
                covered, 100.0 * covered / totalArxiv);
        System.out.printf("  via arXiv location ID:     %,d%n", arxivIdCount.get());
        System.out.printf("  via DOI:                   %,d%n", doiCount.get());
        System.out.printf("Not found in OpenAlex:       %,d  (%.2f%%)%n",
                totalArxiv - covered, 100.0 * (totalArxiv - covered) / totalArxiv);
        System.out.println("Output (matched only): " + outputJsonl);
    }

    private Set<String> loadDoneUrls(String donePath) throws IOException {
        Set<String> done = ConcurrentHashMap.newKeySet();
        Path p = Path.of(donePath);
        if (!Files.exists(p)) return done;
        try (BufferedReader r = new BufferedReader(new FileReader(donePath))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (!line.isBlank()) done.add(line.trim());
            }
        }
        if (!done.isEmpty()) System.out.printf("Resuming: %,d files already done.%n", done.size());
        return done;
    }

    private synchronized void appendDoneUrl(String donePath, String url) throws IOException {
        try (BufferedWriter w = new BufferedWriter(new FileWriter(donePath, true))) {
            w.write(url);
            w.newLine();
        }
    }

    private Map<String, Long> loadInProgress(String path) throws IOException {
        Map<String, Long> map = new LinkedHashMap<>();
        if (!Files.exists(Path.of(path))) return map;
        com.fasterxml.jackson.databind.JsonNode root = mapper.readTree(new File(path));
        root.fields().forEachRemaining(e -> map.put(e.getKey(), e.getValue().asLong()));
        if (!map.isEmpty())
            System.out.printf("In-progress checkpoint: %,d partial files found.%n", map.size());
        return map;
    }

    private void saveInProgress(String path, ConcurrentHashMap<String, AtomicLong> live) throws IOException {
        com.fasterxml.jackson.databind.node.ObjectNode node = mapper.createObjectNode();
        live.forEach((url, counter) -> node.put(url, counter.get()));
        mapper.writeValue(new File(path), node);
    }

    private void loadFoundArxivIds(String outputJsonl, Set<String> into) throws IOException {
        Path p = Path.of(outputJsonl);
        if (!Files.exists(p)) return;
        try (BufferedReader r = new BufferedReader(new FileReader(outputJsonl))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    com.fasterxml.jackson.databind.JsonNode n = mapper.readTree(line);
                    String id = n.path("arxiv_id").asText(null);
                    if (id != null && !id.isBlank()) into.add(id);
                } catch (Exception ignored) {}
            }
        }
    }

    // ── static entry point ─────────────────────────────────────────────────────

    static void main(String[] args) throws Exception {
        Map<String, String> flags = parseArgs(args);

        String arxivPath = require(flags, "--arxiv-path");
        String outputJsonl = require(flags, "--output-jsonl");
        long maxWorks = Long.parseLong(flags.getOrDefault("--max-works", "0")); // 0 = unlimited
        String openAlexFile = flags.get("--openalex-file");
        boolean allFiles = flags.containsKey("--all-files");
        boolean fuzzy = flags.containsKey("--enable-fuzzy");
        String apiKey = flags.get("--api-key");
        long doiDelay = Long.parseLong(flags.getOrDefault("--request-delay-ms", "150"));
        long searchDelay = Long.parseLong(flags.getOrDefault("--search-delay-ms", "500"));

        System.out.println("arXiv path:    " + arxivPath);
        System.out.println("Output file:   " + outputJsonl);
        System.out.println("Mode:          " + (allFiles ? "all files (full coverage scan)" : "single file"));
        if (maxWorks > 0) System.out.println("Max works:     " + String.format("%,d", maxWorks));
        System.out.println("Fuzzy:         " + (fuzzy ? "enabled (API)" : "disabled"));
        System.out.println("API key:       " + (apiKey != null ? "provided" : "none"));
        System.out.println();

        ArxivIndex index = new ArxivIndex(arxivPath, false);
        System.out.println();

        OpenAlexSnapshotStreamer streamer = new OpenAlexSnapshotStreamer();
        OpenAlexClient apiClient = fuzzy ? new OpenAlexClient(doiDelay, searchDelay, apiKey) : null;
        OpenAlexArxivMatcher matcher = new OpenAlexArxivMatcher(index, streamer, apiClient, fuzzy);

        int parallelism = Integer.parseInt(flags.getOrDefault("--parallelism", "1"));

        if (allFiles) {
            List<OpenAlexSnapshotStreamer.FileEntry> files = streamer.resolveAllFiles();
            matcher.runAll(files, outputJsonl, maxWorks, parallelism);
        } else {
            String fileUrl = openAlexFile != null
                    ? OpenAlexSnapshotStreamer.toHttpUrl(openAlexFile)
                    : streamer.resolveFirstFileUrl();
            int limit = maxWorks > 0 ? (int) maxWorks : 500_000;
            matcher.run(fileUrl, outputJsonl, limit);
        }
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> flags = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (args[i].startsWith("--")) {
                flags.put(args[i], (i + 1 < args.length && !args[i + 1].startsWith("--")) ? args[++i] : "true");
            }
        }
        return flags;
    }

    private static String require(Map<String, String> flags, String key) {
        String v = flags.get(key);
        if (v == null) { System.err.println("Missing: " + key); System.exit(1); }
        return v;
    }
}
