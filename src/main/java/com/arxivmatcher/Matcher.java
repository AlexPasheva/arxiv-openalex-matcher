package com.arxivmatcher;

import com.arxivmatcher.model.ArxivPaper;
import com.arxivmatcher.model.MatchResult;
import com.arxivmatcher.model.MatchType;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

class Matcher {

    private final OpenAlexClient client;
    private final CheckpointManager checkpoint;
    private final int totalExpected;

    Matcher(OpenAlexClient client, CheckpointManager checkpoint, int totalExpected) {
        this.client = client;
        this.checkpoint = checkpoint;
        this.totalExpected = totalExpected;
    }

    List<MatchResult> match(List<ArxivPaper> papers) throws IOException {
        List<MatchResult> results = new ArrayList<>(papers.size());
        int doi = 0, fuzzy = 0, none = 0;
        long startMs = System.currentTimeMillis();

        for (int i = 0; i < papers.size(); i++) {
            ArxivPaper paper = papers.get(i);
            MatchResult result = matchOne(paper);
            results.add(result);
            checkpoint.append(result);

            switch (result.matchType) {
                case DOI -> doi++;
                case FUZZY_TITLE -> fuzzy++;
                case NONE -> none++;
            }

            int processed = i + 1;
            if (processed % 100 == 0 || processed == papers.size()) {
                long elapsedMs = System.currentTimeMillis() - startMs;
                String eta = etaString(elapsedMs, processed, totalExpected);
                System.out.printf("[%d/%d] DOI: %d | Fuzzy: %d | None: %d | ETA: %s%n",
                        processed, totalExpected, doi, fuzzy, none, eta);
            }
        }
        return results;
    }

    private MatchResult matchOne(ArxivPaper paper) {
        if (paper.doi != null) {
            var work = client.findByDoi(paper.doi);
            if (work != null) return new MatchResult(paper, work, MatchType.DOI, null);
        }
        var fuzzy = client.findByTitleFuzzy(paper.title);
        if (fuzzy != null) return new MatchResult(paper, fuzzy.work(), MatchType.FUZZY_TITLE, fuzzy.score());
        return new MatchResult(paper, null, MatchType.NONE, null);
    }

    private String etaString(long elapsedMs, int done, int total) {
        if (done == 0) return "?";
        long msPerItem = elapsedMs / done;
        long remainingMs = msPerItem * (total - done);
        long seconds = remainingMs / 1000;
        long hours = seconds / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        if (hours > 0) return String.format("%dh %02dm", hours, minutes);
        if (minutes > 0) return String.format("%dm %02ds", minutes, secs);
        return String.format("%ds", secs);
    }
}
