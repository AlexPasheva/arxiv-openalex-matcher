package com.arxivmatcher.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public class SnapshotLocation {
    public String id;
    public SnapshotSource source;
    @JsonProperty("landing_page_url")
    public String landingPageUrl;
}
