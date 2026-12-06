/*
 * Module  : GeminiEmbeddingSmokeTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-06
 * Version : 1.0
 *
 * Opt-in real Gemini embedding test. It is skipped by the normal Maven suite and only runs with:
 *   $env:AI_API_KEY = $env:GEMINI_API_KEY
 *   $env:AI_EMBEDDING_MODEL = "gemini-embedding-001"
 *   mvn -pl api -am -Dtest=GeminiEmbeddingSmokeTest -Dgemini.smoke=true test
 *
 * It proves that the real provider embeds all bundled chunks, embeds each question, retrieves the
 * expected guide semantically (including cross-lingual questions), and re-indexes after a restart.
 * The key is never printed; only the model identifier and retrieval diagnostics are shown.
 */
package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@EnabledIfSystemProperty(named = "gemini.smoke", matches = "true")
class GeminiEmbeddingSmokeTest {
    private static final String DEFAULT_EMBEDDING_MODEL = "gemini-embedding-001";

    @Test
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    void realGeminiEmbeddingsIndexAllGuidesAndRetrieveSemantically() {
        Map<String, String> values = realValues();
        String embeddingModel = values.get("AI_EMBEDDING_MODEL");
        AiConfig config = AiConfig.of(values);
        GuidanceIndex index = new GuidanceIndex(config);

        List<GuidanceIndex.Hit> humidity = index.search(
                "Pourquoi le bois fissure-t-il lorsque l'humidité relative varie ?", 3);
        assertEmbeddingRetrieval(index, humidity, "Guide température et humidité relative");

        List<GuidanceIndex.Hit> light = index.search(
                "Which light levels and UV filters are recommended for watercolours?", 3);
        assertEmbeddingRetrieval(index, light, "Guide lumière et ultraviolets");

        List<GuidanceIndex.Hit> dust = index.search(
                "Comment protéger les œuvres des poussières et des vibrations pendant des travaux ?", 3);
        assertEmbeddingRetrieval(index, dust, "Guide poussières, polluants et vibrations");

        GuidanceIndex.Diagnostics diagnostics = index.diagnostics();
        assertEquals(embeddingModel, diagnostics.embeddingModel());
        assertEquals(index.chunks().size(), diagnostics.indexedChunks());
        assertEquals(dust.size(), diagnostics.lastResultCount());

        // A new instance represents a JVM restart: no vector store survives, so all chunks are
        // embedded again from the bundled guides and can still answer a new question.
        GuidanceIndex restarted = new GuidanceIndex(config);
        List<GuidanceIndex.Hit> restartedHits = restarted.search(
                "Which light levels and UV filters protect textiles?", 2);
        assertEmbeddingRetrieval(restarted, restartedHits, "Guide lumière et ultraviolets");
        assertEquals(restarted.chunks().size(), restarted.diagnostics().indexedChunks());
        assertEquals(restartedHits.size(), restarted.diagnostics().lastResultCount());

        System.out.println("RAG embedding smoke: " + config.describe());
        System.out.println("RAG embedding smoke: chunks=" + index.chunks().size()
                + " indexed=" + diagnostics.indexedChunks()
                + " method=" + diagnostics.retrievalMethod()
                + " humidityScore=" + round(humidity.getFirst().score())
                + " lightScore=" + round(light.getFirst().score())
                + " dustScore=" + round(dust.getFirst().score())
                + " restartChunks=" + restarted.diagnostics().indexedChunks());
    }

    private static void assertEmbeddingRetrieval(GuidanceIndex index, List<GuidanceIndex.Hit> hits,
                                                 String expectedTitle) {
        assertFalse(hits.isEmpty(), "no retrieval result for " + expectedTitle);
        assertEquals(GuidanceIndex.METHOD_EMBEDDINGS, index.method(),
                "the real embedding path must be active, not keyword fallback");
        assertTrue(index.diagnostics().embeddingInitialized());
        assertFalse(index.diagnostics().embeddingInitializationFailed());
        assertEquals(expectedTitle, hits.getFirst().title());
        assertTrue(hits.getFirst().score() > 0.3, "vector score below the configured threshold");
        assertFalse(hits.getFirst().reference().isBlank());
        assertFalse(hits.getFirst().text().isBlank());
        for (GuidanceIndex.Hit hit : hits) {
            assertFalse(hit.title().isBlank());
            assertFalse(hit.reference().isBlank());
            assertFalse(hit.text().isBlank());
            assertTrue(hit.score() > 0.3);
        }
    }

    private static Map<String, String> realValues() {
        String key = firstNonBlank(System.getenv("AI_API_KEY"), System.getenv("GEMINI_API_KEY"));
        assumeTrue(key != null, "AI_API_KEY or GEMINI_API_KEY must be set for the Gemini embedding smoke test");
        String embeddingModel = firstNonBlank(System.getenv("AI_EMBEDDING_MODEL"), DEFAULT_EMBEDDING_MODEL);
        Map<String, String> values = new HashMap<>();
        values.put("SMART_MUSEUM_ENV", "dev");
        values.put("AI_MODE", "gemini");
        values.put("AI_API_KEY", key);
        values.put("AI_EMBEDDING_MODEL", embeddingModel);
        String chatModel = System.getenv("AI_MODEL");
        if (chatModel != null && !chatModel.isBlank()) values.put("AI_MODEL", chatModel.trim());
        String baseUrl = System.getenv("AI_BASE_URL");
        if (baseUrl != null && !baseUrl.isBlank()) values.put("AI_BASE_URL", baseUrl.trim());
        values.put("MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp");
        return values;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value.trim();
        return null;
    }

    private static double round(double value) {
        return Math.round(value * 1000.0) / 1000.0;
    }
}
