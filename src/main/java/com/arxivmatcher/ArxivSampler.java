package com.arxivmatcher;

import com.arxivmatcher.model.ArxivPaper;
import com.arxivmatcher.model.ArxivRecord;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

class ArxivSampler {

    private final ObjectMapper mapper = new ObjectMapper();

    List<ArxivPaper> sample(String path, int sampleSize, String categoryPrefix,
                            Integer startYear, Integer endYear, Set<String> skipIds) throws IOException {
        List<ArxivPaper> result = new ArrayList<>(sampleSize);
        try (BufferedReader reader = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = reader.readLine()) != null && result.size() < sampleSize) {
                if (line.isBlank()) continue;
                ArxivRecord rec;
                try {
                    rec = mapper.readValue(line, ArxivRecord.class);
                } catch (Exception e) {
                    System.err.println("Skipping malformed line: " + e.getMessage());
                    continue;
                }
                if (!matchesFilters(rec, categoryPrefix, startYear, endYear)) continue;
                String arxivId = rec.id != null ? rec.id.trim() : null;
                if (arxivId == null || arxivId.isBlank()) continue;
                if (skipIds.contains(arxivId)) continue;
                result.add(toArxivPaper(rec, arxivId));
            }
        }
        return result;
    }

    private boolean matchesFilters(ArxivRecord rec, String categoryPrefix, Integer startYear, Integer endYear) {
        if (categoryPrefix != null && (rec.categories == null || !rec.categories.contains(categoryPrefix))) {
            return false;
        }
        if ((startYear != null || endYear != null) && rec.updateDate != null && rec.updateDate.length() >= 4) {
            try {
                int year = Integer.parseInt(rec.updateDate.substring(0, 4));
                if (startYear != null && year < startYear) return false;
                if (endYear != null && year > endYear) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    private ArxivPaper toArxivPaper(ArxivRecord rec, String arxivId) {
        Integer year = null;
        if (rec.updateDate != null && rec.updateDate.length() >= 4) {
            try {
                year = Integer.parseInt(rec.updateDate.substring(0, 4));
            } catch (NumberFormatException ignored) {}
        }
        String doi = rec.doi != null && !rec.doi.isBlank() ? rec.doi.trim() : null;
        return new ArxivPaper(arxivId, doi, rec.title != null ? rec.title.trim() : "", year);
    }
}
