/*
 * Module  : GuidanceIndexTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class GuidanceIndexTest {
    private final GuidanceIndex index = new GuidanceIndex(AiConfig.of(Map.of("AI_MODE", "mock")));

    // 6. EF-11 --------------------------------------------------------------------------------------

    @Test
    void humiditeRelativeReturnsAnExcerptOfTheTemperatureAndHumidityGuide() {
        List<GuidanceIndex.Hit> hits = index.search("humidité relative", 3);
        assertFalse(hits.isEmpty());
        GuidanceIndex.Hit best = hits.getFirst();
        assertEquals("Guide température et humidité relative", best.title());
        assertTrue(best.reference().startsWith("Source"), best.reference());
        assertTrue(best.text().toLowerCase().contains("humidité relative"), best.text());
        assertEquals("keywords", index.method());
    }

    @Test
    void theThreeTeamGuidesAreLoadedWithTheirSources() {
        List<GuidanceIndex.Chunk> chunks = index.chunks();
        assertEquals(3, chunks.stream().map(GuidanceIndex.Chunk::title).distinct().count());
        assertTrue(chunks.stream().allMatch(c -> c.reference().contains("Smart Museum")), "each guide cites its source");
        assertTrue(chunks.size() >= 12);
        assertEquals("Guide lumière et ultraviolets", index.search("lux ultraviolets textiles", 1).getFirst().title());
        assertEquals("Guide poussières, polluants et vibrations", index.search("vibrations chantier", 1).getFirst().title());
        assertTrue(index.search("zzz", 3).isEmpty());
        assertTrue(index.search(" ", 3).isEmpty());
    }

    @Test
    void embeddingFailureFallsBackToKeywords() {
        GuidanceIndex broken = new GuidanceIndex(AiConfig.of(Map.of("AI_MODE", "ollama", "AI_BASE_URL", "http://127.0.0.1:9",
                "AI_MODEL", "llama3", "AI_EMBEDDING_MODEL", "nomic-embed-text", "MCP_SERVER_URL", "http://127.0.0.1:9/api/mcp")));
        assertEquals("Guide température et humidité relative", broken.search("humidité relative", 1).getFirst().title());
        assertEquals("keywords", broken.method());
    }
}
