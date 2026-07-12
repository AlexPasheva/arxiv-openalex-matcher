package com.arxivmatcher.model;

public class MatchResult {
    public final String arxivId;
    public final String arxivTitle;
    public final String arxivDoi;
    public final String openAlexId;
    public final String openAlexTitle;
    public final MatchType matchType;
    public final Double similarityScore;

    public MatchResult(ArxivPaper arxiv, OpenAlexWork openAlex, MatchType matchType, Double similarityScore) {
        this.arxivId = arxiv.arxivId;
        this.arxivTitle = arxiv.title;
        this.arxivDoi = arxiv.doi;
        this.openAlexId = openAlex != null ? openAlex.id : null;
        this.openAlexTitle = openAlex != null ? openAlex.title : null;
        this.matchType = matchType;
        this.similarityScore = similarityScore;
    }
}
