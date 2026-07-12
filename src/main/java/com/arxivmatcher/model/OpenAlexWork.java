package com.arxivmatcher.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public class OpenAlexWork {
    public String id;
    public String title;
}
