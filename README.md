# arxiv-openalex-matcher

**How much of arXiv does OpenAlex actually cover?**

This tool answers that question by streaming the **entire OpenAlex works snapshot —
510 million records across 2,446 gzip files — directly from S3**, matching every record
against a local index of 2.7M arXiv papers. No file is ever written to disk; each stream
is decompressed, scanned, and discarded on the fly.

> **Answer: 99.93%.** 2,709,031 of 2,710,806 arXiv papers are indexed in OpenAlex.
> The 1,752 missing are mostly withdrawn papers, newsletters, and unpublished preprints.

Built as a proof of concept for a larger scientific-papers platform — and as an exercise
in making a laptop chew through half a billion records over an unreliable travel network
without losing progress.

## Results

| Metric | Value |
|---|---:|
| OpenAlex works scanned | 510,372,821 (manifest total) |
| arXiv papers in local index | 2,710,806 |
| **Found in OpenAlex** | **2,709,031 (99.93%)** |
| — via arXiv location ID | 2,681,931 |
| — via journal-DOI cross-reference | 27,157 |
| Not found | 1,752 (0.065%) |

The result was validated, not just accepted: a title-similarity spot check across the
matched corpus (mean similarity 0.994, zero matches below 0.80), a duplicate audit
(51 arXiv IDs appear in multiple OpenAlex records — all deduplication failures on the
OpenAlex side, verified by hand), and a classification of all 1,752 misses
(18 withdrawn/retracted, 29 newsletters and bulletins, 159 DOI edge cases, the rest
genuine coverage gaps — 90.8% of misses have no DOI at all).

## How it works

```mermaid
flowchart LR
    A[arXiv snapshot<br/>2.7M papers, JSONL] -->|load once, ~17s| B[In-memory index<br/>by ID + by DOI]
    M[OpenAlex manifest] -->|2,446 file URLs| Q[Work queue]
    Q --> W1[Worker 1]
    Q --> W2[Worker …]
    Q --> W16[Worker 16]
    W1 & W2 & W16 -->|HTTPS stream + gunzip<br/>line by line| F{Pre-filter<br/>rejects 99.5%}
    F -->|candidates only| P[JSON parse + match]
    B --> P
    P --> R[results.jsonl<br/>+ checkpoints]
```

1. **Index** — the local arXiv snapshot is loaded once into HashMaps keyed by arXiv ID
   and by normalized DOI. Every lookup afterwards is O(1).
2. **Stream** — 16 workers each pull a file URL from the queue, open an HTTPS stream
   straight to the public S3 bucket, and read the gzip line by line. Nothing touches disk.
3. **Pre-filter** — before any JSON parsing, a raw string scan checks five patterns
   (arXiv source ID, preprint-DOI prefixes, landing-page URL, and a DOI extracted
   without parsing and probed against the index). Only ~0.5% of records survive this
   and pay the cost of full deserialization.
4. **Match** — two paths: the arXiv location ID inside the work's `locations` array
   (primary), or the work's journal DOI found in the arXiv index (fallback, catches
   published papers that don't explicitly reference arXiv).
5. **Checkpoint** — continuously, so the run survives anything (see below).

## The performance story

A naive single-stream scan was measured at ~2,300 records/s — a 55+ hour runtime.
Four changes, each driven by a measurement, brought the full scan to ~24 hours of
processing with throughput between ~5,000 and ~14,000+ records/s depending on network:

| Change | Why it mattered |
|---|---|
| **Force HTTP/1.1** | Java's `HttpClient` defaults to HTTP/2, which multiplexed all 16 workers onto **one TCP connection** — 16 streams sharing one pipe's bandwidth. HTTP/1.1 gives each worker its own connection; S3 serves them independently. |
| **64 KB gzip / 256 KB reader buffers** | `GZIPInputStream` defaults to a 512-byte buffer — the decompressor stalled on tiny network reads constantly. Large buffers let the CPU scan at memory speed instead of network-read speed. |
| **String pre-filter before JSON parse** | `String.contains` runs as a SIMD intrinsic and allocates nothing; Jackson builds an object graph per record. Rejecting 99.5% of records before parsing removed almost all parse cost. |
| **O(N) → O(1) match lookup** | The initial ID match scanned a 1.2M-entry map per candidate — up to trillions of comparisons over the run. A second HashMap keyed by arXiv ID made it a single lookup. |

Also measured: raising parallelism from 16 to 32 made throughput *worse* (~5,000 →
~3,000 rec/s) — the network pipe was already saturated, and more connections just
sliced the same bandwidth thinner. 16 was the sweet spot for this link.

## Crash-safe by design

The run was executed while traveling — network switches, laptop sleep, restarts. Three
mechanisms make any interruption cheap:

- **`<output>.done`** — completed file URLs, appended as each finishes; skipped entirely
  on resume
- **`<output>.inprogress`** — a JSON map of in-flight file → records processed, saved
  every 500K records; on resume, workers fast-forward to the saved offset
- **Output reload** — already-matched arXiv IDs are re-read from the output on startup,
  so a resumed run never writes duplicates

Worst case, a hard kill loses a few minutes of skip-ahead work — never data.

## Running it

Requirements: Java 21, the [arXiv metadata snapshot](https://www.kaggle.com/datasets/Cornell-University/arxiv)
(~4.3 GB JSONL), and bandwidth. The OpenAlex bucket is public — no AWS account needed.

```bash
./gradlew shadowJar

# Full coverage scan (the headline run)
java -Xmx2g -jar build/libs/arxiv-openalex-matcher-1.0.jar reverse \
  --arxiv-path   ~/data/arxiv-metadata-oai-snapshot.json \
  --output-jsonl ~/data/coverage-results.jsonl \
  --all-files \
  --parallelism 16
```

Useful flags for `reverse` mode:

| Flag | Default | Purpose |
|---|---|---|
| `--all-files` | off | Scan the whole snapshot (otherwise: one file) |
| `--parallelism N` | 1 | Concurrent S3 streams |
| `--max-works N` | 0 (unlimited) | Stop after N records — for smoke tests |
| `--openalex-file URL` | latest from manifest | Scan one specific snapshot file |

Interrupt at any time; rerun the same command to resume. On macOS, tie a sleep-blocker
to the process for long runs: `java ... & caffeinate -w $!`.

The default (no `reverse` argument) runs a forward matcher instead: it samples the local
arXiv snapshot and matches papers one by one via the OpenAlex REST API — useful for
small targeted checks (`--sample-size`, `--category-prefix`, `--start-year`/`--end-year`,
optional `--api-key`) without streaming the snapshot.

## Data sources

- [OpenAlex](https://openalex.org) works snapshot — public S3 bucket, updated regularly;
  see the [snapshot docs](https://docs.openalex.org/download-all-data/openalex-snapshot)
- [arXiv metadata snapshot](https://www.kaggle.com/datasets/Cornell-University/arxiv) —
  the official Cornell/Kaggle export

## License

[MIT](LICENSE)
