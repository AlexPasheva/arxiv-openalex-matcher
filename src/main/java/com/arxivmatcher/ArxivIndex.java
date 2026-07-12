package com.arxivmatcher;

import com.arxivmatcher.model.ArxivPaper;
import com.arxivmatcher.model.ArxivRecord;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

class ArxivIndex {

    final Set<String> arxivIds = new HashSet<>(3_000_000);
    final Map<String, ArxivPaper> byDoi = new HashMap<>(2_000_000);
    final Map<String, ArxivPaper> byArxivId = new HashMap<>(3_000_000);
    final Map<String, ArxivPaper> byNormalizedTitle;

    String minDate;
    String maxDate;

    private final ObjectMapper mapper = new ObjectMapper();

    ArxivIndex(String arxivPath, boolean loadTitles) throws IOException {
        this.byNormalizedTitle = loadTitles ? new HashMap<>(3_000_000) : null;

        System.out.println("Loading arXiv index from: " + arxivPath);
        long start = System.currentTimeMillis();
        int count = 0;

        try (BufferedReader reader = new BufferedReader(new FileReader(arxivPath))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    ArxivRecord rec = mapper.readValue(line, ArxivRecord.class);
                    if (rec.id == null || rec.id.isBlank()) continue;
                    String id = rec.id.trim();
                    arxivIds.add(id);

                    ArxivPaper paper = toArxivPaper(rec, id);
                    byArxivId.put(id, paper);

                    if (rec.doi != null && !rec.doi.isBlank()) {
                        String normDoi = normalizeDoi(rec.doi);
                        if (normDoi != null) byDoi.put(normDoi, paper);
                    }

                    if (loadTitles && rec.title != null && !rec.title.isBlank()) {
                        byNormalizedTitle.put(normalizeTitle(rec.title), paper);
                    }

                    if (rec.updateDate != null && !rec.updateDate.isBlank()) {
                        if (minDate == null || rec.updateDate.compareTo(minDate) < 0) minDate = rec.updateDate;
                        if (maxDate == null || rec.updateDate.compareTo(maxDate) > 0) maxDate = rec.updateDate;
                    }

                    count++;
                } catch (Exception e) {
                    // skip malformed lines
                }
            }
        }

        long elapsed = System.currentTimeMillis() - start;
        System.out.printf("arXiv index loaded: %,d papers, %,d with DOI — %.1fs%n",
                count, byDoi.size(), elapsed / 1000.0);
        System.out.printf("arXiv date range:   %s → %s%n", minDate, maxDate);
    }

    ArxivPaper lookupById(String arxivId) {
        return byArxivId.get(arxivId);
    }

    ArxivPaper lookupByDoi(String rawDoi) {
        if (rawDoi == null || rawDoi.isBlank()) return null;
        String norm = normalizeDoi(rawDoi);
        return norm != null ? byDoi.get(norm) : null;
    }

    static String normalizeDoi(String doi) {
        if (doi == null || doi.isBlank()) return null;
        String d = doi.trim().toLowerCase();
        for (String prefix : new String[]{"https://doi.org/", "http://doi.org/", "https://dx.doi.org/", "http://dx.doi.org/"}) {
            if (d.startsWith(prefix)) { d = d.substring(prefix.length()); break; }
        }
        return d.isBlank() ? null : d;
    }

    static String normalizeTitle(String title) {
        return title == null ? null : title.toLowerCase().trim().replaceAll("\\s+", " ");
    }

    private ArxivPaper toArxivPaper(ArxivRecord rec, String id) {
        Integer year = null;
        if (rec.updateDate != null && rec.updateDate.length() >= 4) {
            try { year = Integer.parseInt(rec.updateDate.substring(0, 4)); } catch (NumberFormatException ignored) {}
        }
        return new ArxivPaper(id, rec.doi != null ? rec.doi.trim() : null, rec.title, year);
    }
}
