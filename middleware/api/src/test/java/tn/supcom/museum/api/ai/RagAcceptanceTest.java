/*
 * Module  : RagAcceptanceTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-06
 * Version : 1.0
 *
 * Acceptance tests for the conservation RAG. They use the deterministic FakeEmbeddingModel, so the
 * normal Maven suite proves vector retrieval, keyword fallback, source attribution, failure
 * containment and restart/re-indexing without any provider or network access.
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

class RagAcceptanceTest {
    private static final String API_KEY = "rag-acceptance-secret-key-never-log";
    private static final String MODEL = "gemini-embedding-acceptance";

    // ---- realistic questions through the vector path ---------------------------------------------

    @Test
    void frenchHumidityQuestionRetrievesTheHumidityGuideThroughEmbeddings() {
        FakeEmbeddingModel fake = new FakeEmbeddingModel();
        GuidanceIndex index = embeddedIndex(fake);

        List<GuidanceIndex.Hit> hits = index.search("Quel taux d'humidité relative pour le bois ?", 3);

        assertFalse(hits.isEmpty());
        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method());
        assertEquals("Guide température et humidité relative", hits.getFirst().title());
        assertTrue(hits.stream().anyMatch(hit -> hit.title().equals("Guide température et humidité relative")
                && hit.text().toLowerCase().contains("humidité")));
        assertEquals(1, fake.embedAllCalls.get(), "the guide chunks are embedded once");
        assertEquals(1, fake.queryCalls.get(), "the user question is embedded");
        assertEquals(index.chunks().size(), fake.embeddedSegments.size());
    }

    @Test
    void englishHumidityQuestionIsRetrievedSemantically() {
        GuidanceIndex index = embeddedIndex(new FakeEmbeddingModel());
        String question = "What humidity should a wooden collection have?";

        List<GuidanceIndex.Hit> hits = index.search(question, 3);

        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method());
        assertFalse(hits.isEmpty());
        assertEquals("Guide température et humidité relative", hits.getFirst().title());
        assertTrue(hits.stream().anyMatch(hit -> hit.text().toLowerCase().contains("humidité")));
    }

    @Test
    void frenchAndEnglishUvQuestionsRetrieveTheLightGuide() {
        GuidanceIndex index = embeddedIndex(new FakeEmbeddingModel());

        List<GuidanceIndex.Hit> french = index.search(
                "Quels niveaux d'ultraviolets et de lux pour les textiles ?", 3);
        List<GuidanceIndex.Hit> english = index.search(
                "Which UV filters and lux limits protect watercolours?", 3);

        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method());
        assertEquals("Guide lumière et ultraviolets", french.getFirst().title());
        assertEquals("Guide lumière et ultraviolets", english.getFirst().title());
        assertTrue(french.stream().anyMatch(hit -> hit.text().toLowerCase().contains("ultraviolet")));
        assertTrue(english.stream().anyMatch(hit -> hit.text().toLowerCase().contains("ultraviolet")));
        assertEquals(english.size(), index.diagnostics().lastResultCount(),
                "the diagnostics expose the last successful result count");
    }

    @Test
    void dustAndVibrationQuestionRetrievesThePhysicalAgentsGuide() {
        GuidanceIndex index = embeddedIndex(new FakeEmbeddingModel());

        List<GuidanceIndex.Hit> hits = index.search(
                "Quelles précautions contre la poussière et les vibrations pendant un chantier ?", 3);

        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method());
        assertFalse(hits.isEmpty());
        assertEquals("Guide poussières, polluants et vibrations", hits.getFirst().title());
        assertTrue(hits.stream().anyMatch(hit -> hit.text().toLowerCase().contains("vibration")));
    }

    @Test
    void englishParaphraseWithNoSharedVocabularyUsesSemanticRetrieval() {
        GuidanceIndex index = embeddedIndex(new FakeEmbeddingModel());
        String question = "Why do wooden objects crack when moisture swings?";

        List<GuidanceIndex.Hit> hits = index.search(question, 3);

        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method());
        assertFalse(hits.isEmpty());
        assertEquals("Guide température et humidité relative", hits.getFirst().title());
        assertTrue(GuidanceIndex.keywordSearch(index.chunks(), question, 3).isEmpty());
    }

    // ---- unrelated questions and fallback paths --------------------------------------------------

    @Test
    void unrelatedQuestionReturnsNoSourceAndReportsKeywordFallback() {
        GuidanceIndex index = embeddedIndex(new FakeEmbeddingModel());

        List<GuidanceIndex.Hit> hits = index.search("Quelle est la capitale de la France ?", 3);

        assertTrue(hits.isEmpty());
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, index.method());
        assertEquals(0, index.diagnostics().lastResultCount());
        assertTrue(index.diagnostics().embeddingInitialized(),
                "the store exists; only this query had no embedding or keyword match");
        assertTrue(index.diagnostics().indexedChunks() > 0);
    }

    @Test
    void missingEmbeddingModelKeepsFrenchKeywordRetrievalAndNeverClaimsVectors() {
        AtomicInteger factoryCalls = new AtomicInteger();
        GuidanceIndex index = new GuidanceIndex(embeddingConfig(null, API_KEY));
        index.embeddingModelFactory = ignored -> {
            factoryCalls.incrementAndGet();
            return new FakeEmbeddingModel();
        };

        List<GuidanceIndex.Hit> french = index.search("humidité relative", 3);
        List<GuidanceIndex.Hit> english = index.search("Why do wooden objects crack when moisture swings?", 3);

        assertFalse(french.isEmpty());
        assertEquals("Guide température et humidité relative", french.getFirst().title());
        assertTrue(english.isEmpty(), "keyword retrieval lacks the shared vocabulary for this paraphrase");
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, index.method());
        assertEquals(0, factoryCalls.get());
        assertFalse(index.diagnostics().embeddingInitialized());
        assertFalse(index.diagnostics().embeddingInitializationFailed());
        assertNull(index.diagnostics().embeddingModel());
    }

    @Test
    void providerFailureFallsBackToKeywordsWithoutCrashing() {
        GuidanceIndex index = new GuidanceIndex(embeddingConfig(MODEL, API_KEY));
        index.embeddingModelFactory = ignored -> {
            throw new RuntimeException("connection timed out while calling the embeddings provider");
        };
        List<String> logs = new ArrayList<>();

        List<GuidanceIndex.Hit> hits;
        try (LogCapture capture = new LogCapture(logs)) {
            hits = index.search("humidité relative", 3);
        }

        assertFalse(hits.isEmpty());
        assertEquals("Guide température et humidité relative", hits.getFirst().title());
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, index.method());
        assertTrue(index.diagnostics().embeddingInitializationFailed());
        assertFalse(index.diagnostics().embeddingInitialized());
        assertEquals(MODEL, index.diagnostics().embeddingModel());
        assertTrue(logs.stream().anyMatch(line -> line.contains("keyword retrieval active")), logs.toString());
        assertTrue(logs.stream().noneMatch(line -> line.contains(API_KEY)), logs.toString());
    }

    @Test
    void invalidCredentialsFallBackAndRedactTheSecretFromLogs() {
        GuidanceIndex index = new GuidanceIndex(embeddingConfig(MODEL, API_KEY));
        index.embeddingModelFactory = ignored -> {
            throw new RuntimeException("401 Unauthorized: API key not valid: " + API_KEY
                    + " https://generativelanguage.googleapis.com/v1beta/models?key=" + API_KEY);
        };
        List<String> logs = new ArrayList<>();

        List<GuidanceIndex.Hit> hits;
        try (LogCapture capture = new LogCapture(logs)) {
            hits = index.search("humidité relative", 3);
        }

        assertFalse(hits.isEmpty());
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, index.method());
        assertTrue(index.diagnostics().embeddingInitializationFailed());
        assertTrue(logs.stream().anyMatch(line -> line.contains("***")), logs.toString());
        assertTrue(logs.stream().noneMatch(line -> line.contains(API_KEY)), logs.toString());
        assertTrue(logs.stream().noneMatch(line -> line.contains("?key=" + API_KEY)), logs.toString());
    }

    // ---- attribution and lifecycle ---------------------------------------------------------------

    @Test
    void everyHitCarriesTheGuideTitleAndItsSourceReference() {
        GuidanceIndex index = embeddedIndex(new FakeEmbeddingModel());

        List<GuidanceIndex.Hit> hits = index.search(
                "Quels niveaux d'ultraviolets et de lux pour les textiles ?", 5);

        assertFalse(hits.isEmpty());
        for (GuidanceIndex.Hit hit : hits) {
            assertFalse(hit.title().isBlank(), hit.toString());
            assertTrue(GuidanceIndex.GUIDES.stream().anyMatch(path -> path.contains(titleSlug(hit.title()))),
                    "unexpected guide title: " + hit.title());
            assertTrue(hit.reference().startsWith("Source"), hit.reference());
            assertTrue(hit.reference().contains("Smart Museum"), hit.reference());
            assertFalse(hit.text().isBlank());
            assertTrue(hit.score() > 0.3, "vector hit below the configured threshold: " + hit.score());
        }
    }

    @Test
    void aRestartedIndexEmbedsAllGuidesAgainAndStillRetrieves() {
        FakeEmbeddingModel firstModel = new FakeEmbeddingModel();
        AtomicInteger firstFactoryCalls = new AtomicInteger();
        GuidanceIndex first = index(firstModel, firstFactoryCalls);
        assertFalse(first.search("humidité relative", 1).isEmpty());

        FakeEmbeddingModel secondModel = new FakeEmbeddingModel();
        AtomicInteger secondFactoryCalls = new AtomicInteger();
        GuidanceIndex restarted = index(secondModel, secondFactoryCalls);
        List<GuidanceIndex.Hit> hits = restarted.search("ultraviolets et textiles", 1);

        assertFalse(hits.isEmpty());
        assertEquals("Guide lumière et ultraviolets", hits.getFirst().title());
        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, restarted.method());
        assertTrue(restarted.diagnostics().embeddingInitialized());
        assertEquals(restarted.chunks().size(), restarted.diagnostics().indexedChunks());
        assertEquals(restarted.chunks().size(), firstModel.embeddedSegments.size());
        assertEquals(restarted.chunks().size(), secondModel.embeddedSegments.size());
        assertEquals(1, firstModel.embedAllCalls.get());
        assertEquals(1, secondModel.embedAllCalls.get());
        assertEquals(1, firstFactoryCalls.get());
        assertEquals(1, secondFactoryCalls.get());
    }

    // ---- helpers ---------------------------------------------------------------------------------

    private static GuidanceIndex embeddedIndex(FakeEmbeddingModel fake) {
        return index(fake, new AtomicInteger());
    }

    private static GuidanceIndex index(FakeEmbeddingModel fake, AtomicInteger factoryCalls) {
        GuidanceIndex index = new GuidanceIndex(embeddingConfig(MODEL, API_KEY));
        index.embeddingModelFactory = ignored -> {
            factoryCalls.incrementAndGet();
            return fake;
        };
        return index;
    }

    private static AiConfig embeddingConfig(String embeddingModel, String apiKey) {
        Map<String, String> values = new HashMap<>();
        values.put("SMART_MUSEUM_ENV", "dev");
        values.put("AI_MODE", "gemini");
        values.put("AI_API_KEY", apiKey);
        if (embeddingModel != null) values.put("AI_EMBEDDING_MODEL", embeddingModel);
        values.put("MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp");
        return AiConfig.of(values);
    }

    private static String titleSlug(String title) {
        if (title.contains("humidité")) return "temperature-humidite";
        if (title.contains("lumière")) return "lumiere-uv";
        if (title.contains("poussières")) return "poussieres-vibrations";
        return "unknown";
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
