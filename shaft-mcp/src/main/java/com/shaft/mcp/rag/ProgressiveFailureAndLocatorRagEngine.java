package com.shaft.mcp.rag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK 17/25 progressive RAG engine for SHAFT MCP failure triage and locator healing.
 * Zero external dependencies and zero em-dashes.
 */
public final class ProgressiveFailureAndLocatorRagEngine {

    /** Smoothing constant used by reciprocal rank fusion (RRF). */
    public static final int RRF_K = 60;

    /** Maximum permitted root-cause chain hop limit. */
    public static final int MAX_HOPS = 4;

    private static final double BM25_K1 = 1.5;
    private static final double BM25_B = 0.75;
    private static final Pattern TOKEN_SPLIT = Pattern.compile("[^a-z0-9_]+");

    private ProgressiveFailureAndLocatorRagEngine() {
    }

    /** Corrective RAG verdict for a candidate locator-healing strip. */
    public enum CragVerdict {
        /** Candidate locator matches expected DOM tag with high similarity. */
        CORRECT,
        /** Candidate locator requires secondary review or fallback verification. */
        AMBIGUOUS,
        /** Candidate locator is too weak or non-finite and must be rejected. */
        INCORRECT
    }

    /**
     * Indexed failure or page-object document participating in hybrid RAG retrieval.
     *
     * @param docId unique document identifier
     * @param text searchable document body, may be {@code null}
     * @param errorFp error fingerprint identifier, may be {@code null}
     * @param commitSha source commit SHA metadata, may be {@code null}
     * @param locale locale metadata, may be {@code null}
     * @param os operating system metadata, may be {@code null}
     * @param nextHopIds ordered identifiers of linked downstream root-cause documents
     */
    public record RagDocument(
            String docId,
            @Nullable String text,
            @Nullable String errorFp,
            @Nullable String commitSha,
            @Nullable String locale,
            @Nullable String os,
            List<String> nextHopIds) {

        /**
         * Validates required identifier and defensively copies {@code nextHopIds}.
         *
         * @param docId unique document identifier
         * @param text searchable document body, may be {@code null}
         * @param errorFp error fingerprint identifier, may be {@code null}
         * @param commitSha source commit SHA metadata, may be {@code null}
         * @param locale locale metadata, may be {@code null}
         * @param os operating system metadata, may be {@code null}
         * @param nextHopIds ordered identifiers of linked downstream root-cause documents
         */
        public RagDocument {
            Objects.requireNonNull(docId, "docId");
            nextHopIds = List.copyOf(Objects.requireNonNull(nextHopIds, "nextHopIds"));
        }
    }

    /**
     * Hybrid retrieval score entry combining reciprocal rank fusion, BM25, and token cosine scores.
     *
     * @param docId matched document identifier
     * @param rrfScore combined reciprocal rank fusion score
     * @param bm25Score lexical BM25 score
     * @param cosineScore token frequency cosine similarity score
     */
    public record ScoredHit(String docId, double rrfScore, double bm25Score, double cosineScore) {

        /**
         * Validates the required document identifier.
         *
         * @param docId matched document identifier
         * @param rrfScore combined reciprocal rank fusion score
         * @param bm25Score lexical BM25 score
         * @param cosineScore token frequency cosine similarity score
         */
        public ScoredHit {
            Objects.requireNonNull(docId, "docId");
        }
    }

    /**
     * Self-RAG grounding verification gate verdict for a proposed locator heal.
     *
     * @param isRel {@code true} when retrieved snippet is relevant to the query
     * @param isSup {@code true} when proposed heal is supported by evidence and snippet overlap
     * @param isUse {@code true} when proposed heal is non-empty and useful for the query
     * @param approved {@code true} when all three Self-RAG predicates pass
     * @param confidence weighted composite confidence score
     */
    public record SelfRagGateResult(
            boolean isRel,
            boolean isSup,
            boolean isUse,
            boolean approved,
            double confidence) {
    }

    /**
     * Multi-hop root-cause traversal result.
     *
     * @param chain immutable ordered list of visited document identifiers
     * @param hopsUsed number of transitions traversed after the start document
     * @param cycleDetected {@code true} when traversal stopped on a repeated document identifier
     * @param metadataComplete {@code true} when every visited document has non-blank commit, locale, and OS metadata
     */
    public record MultiHopTrace(
            List<String> chain,
            int hopsUsed,
            boolean cycleDetected,
            boolean metadataComplete) {

        /**
         * Defensively copies the traversal chain to preserve immutability.
         *
         * @param chain ordered visited document identifiers
         * @param hopsUsed number of transitions traversed after the start document
         * @param cycleDetected {@code true} when traversal encountered a cycle
         * @param metadataComplete {@code true} when every visited document carries full metadata
         */
        public MultiHopTrace {
            chain = List.copyOf(Objects.requireNonNull(chain, "chain"));
        }
    }

    private record Bm25CorpusStats(
            Map<String, List<String>> tokenized,
            Map<String, Integer> documentFrequencies,
            double avgDocLength,
            int docCount) {
    }

    /**
     * Splits text into lowercase alphanumeric/underscore tokens.
     *
     * @param text raw input string, may be {@code null}
     * @return list of non-blank tokens in encounter order
     */
    public static List<String> tokenize(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        String[] parts = TOKEN_SPLIT.split(text.toLowerCase(Locale.ROOT), -1);
        List<String> out = new ArrayList<>();
        for (String part : parts) {
            if (!part.isBlank()) {
                out.add(part);
            }
        }
        return out;
    }

    /**
     * Computes BM25 lexical relevance scores across {@code docs} for {@code query}.
     *
     * @param query search query text, may be {@code null}
     * @param docs candidate documents to score
     * @return map from document identifier to BM25 score
     */
    public static Map<String, Double> computeBm25Scores(@Nullable String query, List<RagDocument> docs) {
        Objects.requireNonNull(docs, "docs");
        List<String> qTokens = tokenize(query);
        Map<String, Double> scores = new HashMap<>();
        if (qTokens.isEmpty() || docs.isEmpty()) {
            return scores;
        }
        Bm25CorpusStats stats = buildCorpusStats(docs);
        for (RagDocument doc : docs) {
            List<String> toks = stats.tokenized().get(doc.docId());
            if (toks == null) {
                continue;
            }
            scores.put(doc.docId(), scoreDocumentBm25(qTokens, toks, stats));
        }
        return scores;
    }

    /**
     * Computes token-frequency cosine similarity scores across {@code docs} for {@code query}.
     *
     * @param query search query text, may be {@code null}
     * @param docs candidate documents to score
     * @return map from document identifier to cosine similarity score in {@code [0, 1]}
     */
    public static Map<String, Double> computeTokenCosineScores(@Nullable String query, List<RagDocument> docs) {
        Objects.requireNonNull(docs, "docs");
        List<String> qTokens = tokenize(query);
        Map<String, Double> scores = new HashMap<>();
        if (qTokens.isEmpty() || docs.isEmpty()) {
            return scores;
        }
        Map<String, Integer> qVec = toFreq(qTokens);
        double qNorm = norm(qVec);
        for (RagDocument doc : docs) {
            scores.put(doc.docId(), scoreDocumentCosine(qVec, qNorm, doc));
        }
        return scores;
    }

    /**
     * Runs hybrid BM25 and token-cosine retrieval fused with reciprocal rank fusion (RRF).
     *
     * @param query search query text, may be {@code null}
     * @param docs candidate documents to rank
     * @return hits sorted by descending RRF score, then ascending document ID
     */
    public static List<ScoredHit> hybridBm25CosineRrf(@Nullable String query, List<RagDocument> docs) {
        Objects.requireNonNull(docs, "docs");
        Map<String, Double> bm25 = computeBm25Scores(query, docs);
        Map<String, Double> cosine = computeTokenCosineScores(query, docs);

        Map<String, Double> rrf = new HashMap<>();
        addRrfContribution(rrf, sortIdsDesc(bm25));
        addRrfContribution(rrf, sortIdsDesc(cosine));

        List<ScoredHit> hits = new ArrayList<>();
        for (Map.Entry<String, Double> e : rrf.entrySet()) {
            String id = e.getKey();
            hits.add(new ScoredHit(id, e.getValue(), bm25.getOrDefault(id, 0.0), cosine.getOrDefault(id, 0.0)));
        }
        hits.sort(Comparator.comparingDouble(ScoredHit::rrfScore).reversed()
                .thenComparing(ScoredHit::docId));
        return hits;
    }

    /**
     * Grades a locator-healing candidate strip using CRAG thresholds.
     * Non-finite similarity scores fail closed as {@link CragVerdict#INCORRECT}.
     *
     * @param similarity similarity score in {@code [0, 1]}
     * @param domTagMatches {@code true} when the candidate DOM tag matches the original target tag
     * @return corrective RAG verdict
     */
    public static CragVerdict gradeLocatorHealStrip(double similarity, boolean domTagMatches) {
        if (!Double.isFinite(similarity)) {
            return CragVerdict.INCORRECT;
        }
        if (domTagMatches && similarity >= 0.70) {
            return CragVerdict.CORRECT;
        }
        if (similarity >= 0.40) {
            return CragVerdict.AMBIGUOUS;
        }
        return CragVerdict.INCORRECT;
    }

    /**
     * Evaluates the Self-RAG relevance, support, and usefulness gates for a proposed locator heal.
     *
     * @param query failure query text, may be {@code null}
     * @param retrievedSnippet retrieved evidence snippet, may be {@code null}
     * @param proposedHeal proposed healed locator or snippet, may be {@code null}
     * @param hasEvidencePointer {@code true} when the heal links to an explicit evidence pointer
     * @return Self-RAG gate decision and confidence score
     */
    public static SelfRagGateResult evaluateSelfRagHealGate(
            @Nullable String query,
            @Nullable String retrievedSnippet,
            @Nullable String proposedHeal,
            boolean hasEvidencePointer) {
        Set<String> q = new HashSet<>(tokenize(query));
        Set<String> r = new HashSet<>(tokenize(retrievedSnippet));
        Set<String> h = new HashSet<>(tokenize(proposedHeal));

        double rel = overlap(q, r);
        double sup = overlap(h, r);
        boolean isRel = rel >= 0.25;
        boolean isSup = hasEvidencePointer && sup >= 0.35;
        boolean isUse = !h.isEmpty() && overlap(q, h) >= 0.20;
        double conf = (rel * 0.3) + (sup * 0.5) + (isUse ? 0.2 : 0.0);
        return new SelfRagGateResult(isRel, isSup, isUse, isRel && isSup && isUse, conf);
    }

    /**
     * Follows linked root-cause documents from {@code startDocId} up to {@code min(maxHops, MAX_HOPS)}.
     *
     * @param startDocId starting document identifier, may be {@code null}
     * @param index lookup map from document identifier to {@link RagDocument}
     * @param maxHops requested hop budget, clamped to {@code [1, MAX_HOPS]}
     * @return immutable traversal trace including cycle and metadata completeness flags
     */
    public static MultiHopTrace traceRootCauseChain(
            @Nullable String startDocId,
            Map<String, RagDocument> index,
            int maxHops) {
        Objects.requireNonNull(index, "index");
        if (startDocId == null) {
            return new MultiHopTrace(List.of(), 0, false, true);
        }
        int cap = Math.max(1, Math.min(maxHops, MAX_HOPS));
        Set<String> visited = new LinkedHashSet<>();
        boolean cycle = false;
        boolean metadataComplete = true;
        String current = startDocId;

        for (int hop = 0; hop <= cap; hop++) {
            RagDocument doc = index.get(current);
            if (doc == null) {
                break;
            }
            if (!visited.add(current)) {
                cycle = true;
                break;
            }
            if (!hasCompleteMetadata(doc)) {
                metadataComplete = false;
            }
            if (doc.nextHopIds().isEmpty() || hop == cap) {
                break;
            }
            current = doc.nextHopIds().get(0);
        }
        int hopsUsed = Math.max(0, visited.size() - 1);
        return new MultiHopTrace(List.copyOf(visited), hopsUsed, cycle, metadataComplete);
    }

    private static Bm25CorpusStats buildCorpusStats(List<RagDocument> docs) {
        Map<String, List<String>> tokenized = new HashMap<>();
        Map<String, Integer> df = new HashMap<>();
        double totalLen = 0.0;

        for (RagDocument doc : docs) {
            List<String> toks = tokenize(combinedDocText(doc));
            tokenized.put(doc.docId(), toks);
            totalLen += toks.size();
            for (String token : new HashSet<>(toks)) {
                df.put(token, df.getOrDefault(token, 0) + 1);
            }
        }
        double avgdl = Math.max(totalLen / docs.size(), 1e-9);
        return new Bm25CorpusStats(tokenized, df, avgdl, docs.size());
    }

    private static double scoreDocumentBm25(
            List<String> qTokens, List<String> docTokens, Bm25CorpusStats stats) {
        Map<String, Integer> tf = toFreq(docTokens);
        double score = 0.0;
        for (String qt : qTokens) {
            int freq = tf.getOrDefault(qt, 0);
            if (freq == 0) {
                continue;
            }
            int docFreq = stats.documentFrequencies().getOrDefault(qt, 0);
            double idf = Math.log(1.0 + (stats.docCount() - docFreq + 0.5) / (docFreq + 0.5));
            double denom = freq + BM25_K1 * (1.0 - BM25_B + BM25_B * (docTokens.size() / stats.avgDocLength()));
            score += idf * ((freq * (BM25_K1 + 1.0)) / denom);
        }
        return score;
    }

    private static double scoreDocumentCosine(
            Map<String, Integer> qVec, double qNorm, RagDocument doc) {
        Map<String, Integer> dVec = toFreq(tokenize(combinedDocText(doc)));
        double dNorm = norm(dVec);
        if (qNorm == 0.0 || dNorm == 0.0) {
            return 0.0;
        }
        double dot = 0.0;
        for (Map.Entry<String, Integer> e : qVec.entrySet()) {
            dot += e.getValue() * dVec.getOrDefault(e.getKey(), 0);
        }
        return dot / (qNorm * dNorm);
    }

    private static String combinedDocText(RagDocument doc) {
        String text = doc.text() == null ? "" : doc.text();
        String errorFp = doc.errorFp() == null ? "" : doc.errorFp();
        return text + " " + errorFp;
    }

    private static boolean hasCompleteMetadata(RagDocument doc) {
        return !isBlank(doc.commitSha()) && !isBlank(doc.locale()) && !isBlank(doc.os());
    }

    private static boolean isBlank(@Nullable String s) {
        return s == null || s.isBlank();
    }

    private static double overlap(Set<String> a, Set<String> b) {
        if (a.isEmpty()) {
            return 0.0;
        }
        int hit = 0;
        for (String t : a) {
            if (b.contains(t)) {
                hit++;
            }
        }
        return (double) hit / a.size();
    }

    private static Map<String, Integer> toFreq(List<String> toks) {
        Map<String, Integer> map = new HashMap<>();
        for (String t : toks) {
            map.put(t, map.getOrDefault(t, 0) + 1);
        }
        return map;
    }

    private static double norm(Map<String, Integer> vec) {
        double sum = 0.0;
        for (int v : vec.values()) {
            sum += (double) v * v;
        }
        return Math.sqrt(sum);
    }

    private static List<String> sortIdsDesc(Map<String, Double> map) {
        List<Map.Entry<String, Double>> entries = new ArrayList<>(map.entrySet());
        entries.sort((a, b) -> {
            int c = Double.compare(b.getValue(), a.getValue());
            return c != 0 ? c : a.getKey().compareTo(b.getKey());
        });
        List<String> ids = new ArrayList<>(entries.size());
        for (Map.Entry<String, Double> e : entries) {
            ids.add(e.getKey());
        }
        return ids;
    }

    private static void addRrfContribution(Map<String, Double> rrf, List<String> orderedIds) {
        for (int i = 0; i < orderedIds.size(); i++) {
            String id = orderedIds.get(i);
            rrf.put(id, rrf.getOrDefault(id, 0.0) + (1.0 / (RRF_K + i + 1)));
        }
    }
}
