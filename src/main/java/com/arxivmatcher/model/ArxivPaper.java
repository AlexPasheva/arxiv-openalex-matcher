package com.arxivmatcher.model;

public class ArxivPaper {
    public final String arxivId;
    public final String doi;
    public final String title;
    public final Integer year;

    public ArxivPaper(String arxivId, String doi, String title, Integer year) {
        this.arxivId = arxivId;
        this.doi = doi;
        this.title = title;
        this.year = year;
    }
}
