package com.arxivmatcher.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public class ArxivRecord {
    public String id;
    public String title;
    public String doi;
    public String categories;
    @JsonProperty("update_date")
    public String updateDate;
}
