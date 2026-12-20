package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Prompts versionnes : chargement des fichiers, empreinte, selection de version. Les empreintes attendues
 * sont celles des anciennes constantes Java (commit fbdcab4) : l'extraction en fichiers n'a pas change un
 * seul caractere du texte envoye au modele.
 */
class PromptRegistryTest {
    private static final PromptRegistry PROMPTS = PromptRegistry.instance();

    private static String sha256(String text) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void allPromptFilesAreLoadedWithIdVersionDescriptionAndHash() throws Exception {
        assertEquals(List.of("assistant.v1", "assistant.v2", "assistant.v3", "explain-action.v1"),
                PROMPTS.all().stream().map(PromptRegistry.Prompt::reference).toList());
        for (PromptRegistry.Prompt p : PROMPTS.all()) {
            assertFalse(p.description().isBlank(), p.reference());
            assertFalse(p.text().contains("\n"), "texte sur une ligne : " + p.reference());
            assertFalse(p.text().contains("---"), "en-tete exclu : " + p.reference());
            assertEquals(sha256(p.text()), p.sha256(), p.reference());
        }
    }

    @Test
    void extractedPromptsAreByteIdenticalToTheFormerJavaConstants() {
        assertEquals("0d6ebc2b1311016a6129583b001e970448d20728a2c3aa74259d26f2eee45b3a",
                PROMPTS.version("assistant", 2).orElseThrow().sha256());
        assertEquals("4226540e0253483050cf3e8e38c0418ce8178f20b5d8f2937c2fa2dd1f779009",
                PROMPTS.version("assistant", 1).orElseThrow().sha256());
        assertEquals("48431d1277143d207715d53d681f04215bfe196ed46cad334e53bfa50a06c6f3",
                PROMPTS.latest("explain-action").sha256());
    }

    @Test
    void versionSelectionAcceptsEmptyNumberOrVPrefixAndRejectsUnknownVersions() {
        assertEquals(3, PROMPTS.select("assistant", null).version());
        assertEquals(3, PROMPTS.select("assistant", " ").version());
        assertEquals(1, PROMPTS.select("assistant", "1").version());
        assertEquals(1, PROMPTS.select("assistant", "V1").version());
        assertThrows(IllegalArgumentException.class, () -> PROMPTS.select("assistant", "9"));
        assertThrows(IllegalArgumentException.class, () -> PROMPTS.select("assistant", "latest"));
        assertThrows(IllegalStateException.class, () -> PROMPTS.latest("inconnu"));
    }

    @Test
    void anUnknownPromptVersionIsAConfigurationProblemAndTheDescriptionShowsThePromptInUse() {
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_PROMPT_VERSION", "1")).problem().isEmpty());
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_PROMPT_VERSION", "7")).problem().orElseThrow()
                .contains("AI_PROMPT_VERSION"));
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_PRICE_INPUT_PER_MTOK", "-1")).problem().isPresent());
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_PRICE_OUTPUT_PER_MTOK", "abc")).problem().isPresent());
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_RUNS_TTL_DAYS", "0")).problem().isPresent());
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_RUNS_TTL_DAYS", "366")).problem().isPresent());
        assertEquals(30, AiConfig.of(Map.of()).runsTtlDays());
        String hash = PROMPTS.version("assistant", 1).orElseThrow().sha256().substring(0, 12);
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_PROMPT_VERSION", "v1")).describe()
                .contains("prompt=assistant.v1/" + hash));
    }

    @Test
    void malformedPromptFilesAreRejected() {
        assertThrows(IllegalStateException.class, () -> PromptRegistry.parse("x.md", "sans en-tete"));
        assertThrows(IllegalStateException.class, () -> PromptRegistry.parse("x.md", "---\nid: a\nversion: 1\n"));
        assertThrows(IllegalStateException.class, () -> PromptRegistry.parse("x.md", "---\nid: A B\nversion: 1\n---\ntexte"));
        assertThrows(IllegalStateException.class, () -> PromptRegistry.parse("x.md", "---\nid: a\nversion: 0\n---\ntexte"));
        PromptRegistry.Prompt p = PromptRegistry.parse("x.md", "---\r\nid: a\r\nversion: 3\r\ndescription: d\r\n---\r\n  un\r\n\r\ndeux  \r\n");
        assertEquals("un deux", p.text());
        assertEquals("a.v3", p.reference());
    }
}
