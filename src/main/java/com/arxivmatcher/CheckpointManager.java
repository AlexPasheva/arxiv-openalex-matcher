package com.arxivmatcher;

import com.arxivmatcher.model.MatchResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

class CheckpointManager implements Closeable {

    private final Path outputPath;
    private final ObjectMapper mapper = new ObjectMapper();
    private final BufferedWriter writer;

    CheckpointManager(String outputPath) throws IOException {
        this.outputPath = Path.of(outputPath);
        // Append so a resumed run adds to existing results.
        this.writer = new BufferedWriter(new FileWriter(outputPath, true));
    }

    /** Read already-processed arxiv IDs from an existing checkpoint file. */
    static Set<String> loadDone(String outputPath) throws IOException {
        Path p = Path.of(outputPath);
        Set<String> done = new HashSet<>();
        if (!Files.exists(p)) return done;
        ObjectMapper m = new ObjectMapper();
        try (BufferedReader reader = new BufferedReader(new FileReader(p.toFile()))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    String id = m.readTree(line).path("arxiv_id").asText(null);
                    if (id != null) done.add(id);
                } catch (Exception ignored) {}
            }
        }
        return done;
    }

    void append(MatchResult result) throws IOException {
        ObjectNode node = mapper.createObjectNode();
        node.put("arxiv_id", result.arxivId);
        node.put("arxiv_title", result.arxivTitle);
        node.put("arxiv_doi", result.arxivDoi);
        node.put("openalex_id", result.openAlexId);
        node.put("openalex_title", result.openAlexTitle);
        node.put("match_type", result.matchType.name());
        if (result.similarityScore != null) {
            node.put("similarity_score", result.similarityScore);
        } else {
            node.putNull("similarity_score");
        }
        writer.write(mapper.writeValueAsString(node));
        writer.newLine();
        writer.flush();
    }

    @Override
    public void close() throws IOException {
        writer.close();
    }
}
