package com.arxivmatcher.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public class OpenAlexSnapshotWork {
    public String id;
    public String title;
    public String doi;
    public List<SnapshotLocation> locations;
}
