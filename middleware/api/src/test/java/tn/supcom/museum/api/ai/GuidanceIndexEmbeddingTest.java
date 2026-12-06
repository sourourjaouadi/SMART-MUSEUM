/*
 * Module  : GuidanceIndexEmbeddingTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-06
 * Version : 1.0
 *
 * Deterministic tests proving that the optional vector path really embeds every guide chunk,
 * embeds the user query, retrieves from the in-memory store and falls back safely to keywords.
 */
package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class GuidanceIndexEmbeddingTest {
    private static final String API_KEY = "fake-embedding-key-never-log";
    private static final String MODEL = "gemini-embedding-test";

    @Test
    void successfulInitializationEmbedsEveryChunkAndUsesVectorRetrieval() {
        FakeEmbeddingModel fake = new FakeEmbeddingModel();
        AtomicInteger factoryCalls = new AtomicInteger();
        GuidanceIndex index = index(fake, factoryCalls);

        List<GuidanceIndex.Hit> hits = index.search("condensation dans la réserve", 3);

        assertFalse(hits.isEmpty());
        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method());
        assertEquals("Guide température et humidité relative", hits.getFirst().title());
        assertTrue(hits.getFirst().reference().startsWith("Source"), hits.getFirst().reference());
        assertTrue(hits.getFirst().text().toLowerCase().contains("humidité"));

        GuidanceIndex.Diagnostics diagnostics = index.diagnostics();
        assertTrue(diagnostics.embeddingInitialized());
        assertFalse(diagnostics.embeddingInitializationFailed());
        assertEquals(MODEL, diagnostics.embeddingModel());
        assertEquals(index.chunks().size(), diagnostics.indexedChunks());
        assertEquals(index.chunks().size(), fake.embeddedSegments.size());
        assertEquals(1, fake.embedAllCalls.get());
        assertEquals(1, fake.queryCalls.get());
        assertEquals(1, factoryCalls.get());
        assertTrue(fake.embeddedSegments.stream().allMatch(segment ->
                segment.metadata().getString("title") != null
                        && segment.metadata().getString("reference") != null
                        && !segment.metadata().getString("reference").isBlank()));
    }

    @Test
    void semanticParaphraseUsesEmbeddingsEvenWhenKeywordSearchFindsNothing() {
        GuidanceIndex index = index(new FakeEmbeddingModel(), new AtomicInteger());
        String paraphrased = "Why do wooden objects crack when moisture swings?";

        List<GuidanceIndex.Hit> hits = index.search(paraphrased, 5);

        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method());
        assertFalse(hits.isEmpty());
        assertEquals("Guide température et humidité relative", hits.getFirst().title());
        assertTrue(GuidanceIndex.keywordSearch(index.chunks(), paraphrased, 5).isEmpty(),
                "the paraphrase contains none of the French guide vocabulary");
    }

    @Test
    void embeddingFailureFallsBackToKeywordsAndNeverLeaksCredentials() {
        GuidanceIndex index = new GuidanceIndex(embeddingConfig(MODEL));
        index.embeddingModelFactory = ignored -> {
            throw new RuntimeException("API key not valid: " + API_KEY);
        };

        List<GuidanceIndex.Hit> hits;
        List<String> logs = new ArrayList<>();
        try (LogCapture capture = new LogCapture(logs)) {
            hits = index.search("humidité relative", 3);
        }

        assertFalse(hits.isEmpty());
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, index.method());
        assertEquals("Guide température et humidité relative", hits.getFirst().title());
        assertTrue(logs.stream().anyMatch(line -> line.contains("***")), logs.toString());
        assertTrue(logs.stream().noneMatch(line -> line.contains(API_KEY)), logs.toString());

        GuidanceIndex.Diagnostics diagnostics = index.diagnostics();
        assertFalse(diagnostics.embeddingInitialized());
        assertTrue(diagnostics.embeddingInitializationFailed());
        assertEquals(MODEL, diagnostics.embeddingModel());
        assertEquals(hits.size(), diagnostics.lastResultCount());
    }

    @Test
    void anUnmatchedQueryReturnsNoMisleadingSourceAndUsesKeywordFallback() {
        GuidanceIndex index = index(new FakeEmbeddingModel(), new AtomicInteger());

        List<GuidanceIndex.Hit> hits = index.search("Quelle est la capitale de la France ?", 3);

        assertTrue(hits.isEmpty());
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, index.method());
        assertEquals(0, index.diagnostics().lastResultCount());
        assertTrue(index.diagnostics().embeddingInitialized(),
                "the store is still initialized; only this query found no vector match");
    }

    @Test
    void guideChunksAreEmbeddedOnlyOnceAcrossSearches() {
        FakeEmbeddingModel fake = new FakeEmbeddingModel();
        AtomicInteger factoryCalls = new AtomicInteger();
        GuidanceIndex index = index(fake, factoryCalls);

        assertFalse(index.search("humidité relative", 3).isEmpty());
        assertFalse(index.search("ultraviolets et textiles", 3).isEmpty());

        assertEquals(1, factoryCalls.get(), "the embedding model is built once");
        assertEquals(1, fake.embedAllCalls.get(), "guide chunks are embedded once");
        assertEquals(2, fake.queryCalls.get(), "each question is embedded");
        assertEquals(index.chunks().size(), fake.embeddedSegments.size());
    }

    @Test
    void missingEmbeddingConfigurationUsesKeywordsWithoutBuildingAModel() {
        AtomicInteger factoryCalls = new AtomicInteger();
        GuidanceIndex index = new GuidanceIndex(embeddingConfig(null));
        index.embeddingModelFactory = ignored -> {
            factoryCalls.incrementAndGet();
            return new FakeEmbeddingModel();
        };

        List<GuidanceIndex.Hit> hits = index.search("humidité relative", 3);

        assertFalse(hits.isEmpty());
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, index.method());
        assertEquals(0, factoryCalls.get());
        assertFalse(index.diagnostics().embeddingInitialized());
        assertFalse(index.diagnostics().embeddingInitializationFailed());
        assertNull(index.diagnostics().embeddingModel());
    }

    @Test
    void aRestartedIndexCanReindexAllBundledGuides() {
        FakeEmbeddingModel firstModel = new FakeEmbeddingModel();
        GuidanceIndex first = index(firstModel, new AtomicInteger());
        first.search("humidité relative", 1);

        FakeEmbeddingModel secondModel = new FakeEmbeddingModel();
        GuidanceIndex second = index(secondModel, new AtomicInteger());
        second.search("ultraviolets et textiles", 1);

        assertEquals(first.chunks().size(), firstModel.embeddedSegments.size());
        assertEquals(second.chunks().size(), secondModel.embeddedSegments.size());
        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, second.method());
        assertTrue(second.diagnostics().embeddingInitialized());
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static GuidanceIndex index(FakeEmbeddingModel fake, AtomicInteger factoryCalls) {
        GuidanceIndex index = new GuidanceIndex(embeddingConfig(MODEL));
        index.embeddingModelFactory = ignored -> {
            factoryCalls.incrementAndGet();
            return fake;
        };
        return index;
    }

    private static AiConfig embeddingConfig(String embeddingModel) {
        Map<String, String> values = new HashMap<>();
        values.put("SMART_MUSEUM_ENV", "dev");
        values.put("AI_MODE", "gemini");
        values.put("AI_API_KEY", API_KEY);
        if (embeddingModel != null) values.put("AI_EMBEDDING_MODEL", embeddingModel);
        values.put("MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp");
        return AiConfig.of(values);
    }

    private static final class LogCapture implements AutoCloseable {
        private final Logger logger = Logger.getLogger(GuidanceIndex.class.getName());
        private final Level previousLevel = logger.getLevel();
        private final Handler handler;

        private LogCapture(List<String> lines) {
            handler = new Handler() {
                @Override public void publish(LogRecord record) {
                    lines.add(record.getMessage() + (record.getThrown() == null ? "" : " " + record.getThrown()));
                }
                @Override public void flush() { }
                @Override public void close() { }
            };
            logger.addHandler(handler);
            logger.setLevel(Level.ALL);
        }

        @Override public void close() {
            logger.removeHandler(handler);
            logger.setLevel(previousLevel);
        }
    }
}
