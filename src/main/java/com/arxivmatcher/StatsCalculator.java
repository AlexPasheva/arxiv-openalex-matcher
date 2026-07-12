package com.arxivmatcher;

import com.arxivmatcher.model.MatchResult;
import com.arxivmatcher.model.MatchType;

import java.util.List;

class StatsCalculator {

    void print(List<MatchResult> results, String outputPath) {
        int total = results.size();
        int withDoi = 0, matchedByDoi = 0, matchedByFuzzy = 0, unmatched = 0;

        for (MatchResult r : results) {
            if (r.arxivDoi != null && !r.arxivDoi.isBlank()) withDoi++;
            if (r.matchType == MatchType.DOI) matchedByDoi++;
            else if (r.matchType == MatchType.FUZZY_TITLE) matchedByFuzzy++;
            else unmatched++;
        }

        System.out.println();
        System.out.println("=== Results ===");
        System.out.printf("Total sample:           %5d%n", total);
        System.out.printf("With DOI:               %5d  (%s)%n", withDoi, pct(withDoi, total));
        System.out.printf("Matched by DOI:         %5d  (%s of total | %s of with-DOI)%n",
                matchedByDoi, pct(matchedByDoi, total), pct(matchedByDoi, withDoi));
        System.out.printf("Matched by fuzzy title: %5d  (%s)%n", matchedByFuzzy, pct(matchedByFuzzy, total));
        System.out.printf("Unmatched:              %5d  (%s)%n", unmatched, pct(unmatched, total));
        System.out.println("Output: " + outputPath);
    }

    private String pct(int part, int total) {
        if (total == 0) return "n/a";
        return String.format("%.1f%%", 100.0 * part / total);
    }
}
