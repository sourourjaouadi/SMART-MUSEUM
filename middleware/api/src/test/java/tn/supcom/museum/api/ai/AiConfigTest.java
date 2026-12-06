package tn.supcom.museum.api.ai;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.*;

class AiConfigTest {
    private static Map<String, String> remoteConfig(String profile, String mcpUrl) {
        Map<String, String> values = new HashMap<>();
        values.put("AI_MODE", "ollama");
        values.put("AI_BASE_URL", "http://localhost:11434");
        values.put("AI_MODEL", "llama3.2");
        if (profile != null) values.put("SMART_MUSEUM_ENV", profile);
        if (mcpUrl != null) values.put("MCP_SERVER_URL", mcpUrl);
        return values;
    }

    private static Map<String, String> providerConfig(String mode, String baseUrl, String model, String apiKey) {
        Map<String, String> values = remoteConfig("dev", "http://localhost:8080/api/mcp");
        values.put("AI_MODE", mode);
        if (baseUrl != null) values.put("AI_BASE_URL", baseUrl);
        else values.remove("AI_BASE_URL");
        if (model != null) values.put("AI_MODEL", model);
        else values.remove("AI_MODEL");
        if (apiKey != null) values.put("AI_API_KEY", apiKey);
        return values;
    }

    @Test
    void validatesOllamaProviderConfiguration() {
        AiConfig valid = AiConfig.of(providerConfig("ollama", "http://localhost:11434", "llama3.2", null));
        assertTrue(valid.problem().isEmpty());
        assertEquals("http://localhost:11434", valid.baseUrl());
        assertEquals("llama3.2", valid.model());

        assertTrue(AiConfig.of(providerConfig("ollama", "file:///tmp/model", "llama3.2", null)).problem().isPresent());
        assertTrue(AiConfig.of(providerConfig("ollama", "http://localhost:11434", null, null)).problem().isPresent());
    }

    @Test
    void validatesOpenAiCompatibleProviderAndRequiresApiKey() {
        AiConfig valid = AiConfig.of(providerConfig("openai", "https://provider.example.test/v1", "model-id", "test-key"));
        assertTrue(valid.problem().isEmpty());
        assertEquals("https://provider.example.test/v1", valid.baseUrl());
        assertEquals("model-id", valid.model());
        assertEquals("test-key", valid.apiKey());

        assertTrue(AiConfig.of(providerConfig("openai", "https://provider.example.test/v1", "model-id", null))
                .problem().orElseThrow().contains("AI_API_KEY"));
    }

    @Test
    void providerUrlValidationRejectsCredentialBearingAndMalformedUrls() {
        for (String url : new String[] {
                "not-a-url",
                "ftp://provider.example.test/v1",
                "https://",
                "https://provider.example.test:/v1",
                "https://provider.example.test:99999/v1",
                "https://user:password@provider.example.test/v1",
                "https://provider.example.test/v1?api_key=secret",
                "https://provider.example.test/v1#fragment"
        }) {
            assertTrue(AiConfig.of(providerConfig("openai", url, "model-id", "test-key")).problem().isPresent(), url);
        }
    }

    @Test
    void acceptsProductionHttpsMcpUrl() {
        AiConfig config = AiConfig.of(remoteConfig("prod", "https://api.example.test/api/mcp"));

        assertTrue(config.problem().isEmpty());
    }

    @Test
    void rejectsProductionHttpMcpUrl() {
        AiConfig config = AiConfig.of(remoteConfig("prod", "http://api.example.test/api/mcp"));

        assertTrue(config.problem().orElseThrow().contains("HTTPS"));
    }

    @Test
    void acceptsHttpOnlyInExplicitDevelopmentProfile() {
        AiConfig config = AiConfig.of(remoteConfig("dev", "http://localhost:8080/api/mcp"));

        assertTrue(config.problem().isEmpty());
    }

    @Test
    void rejectsMissingProfileOrMcpUrl() {
        assertTrue(AiConfig.of(remoteConfig(null, "https://api.example.test/api/mcp")).problem().isPresent());
        assertTrue(AiConfig.of(remoteConfig("prod", null)).problem().isPresent());
    }

    @Test
    void rejectsMalformedProfileAndMissingRemoteModelConfiguration() {
        assertTrue(AiConfig.of(remoteConfig("production", "https://api.example.test/api/mcp")).problem().isPresent());
        assertTrue(AiConfig.of(Map.of("SMART_MUSEUM_ENV", "prod", "AI_MODE", "ollama",
                "MCP_SERVER_URL", "https://api.example.test/api/mcp")).problem().isPresent());
    }

    @Test
    void rejectsInvalidAndMalformedMcpUrls() {
        for (String url : new String[] {
                "not-a-url",
                "ftp://api.example.test/api/mcp",
                "https://",
                "https://api.example.test:/api/mcp",
                "http://api.example.test:99999/api/mcp",
                "https://user:password@api.example.test/api/mcp",
                "https://api.example.test/api/mcp?token=value",
                "https://api.example.test/api/mcp#fragment"
        }) {
            assertTrue(AiConfig.of(remoteConfig("dev", url)).problem().isPresent(), url);
        }
    }

    @Test
    void keepsMockModeIndependentOfRemoteMcpConfiguration() {
        assertTrue(AiConfig.of(Map.of()).problem().isEmpty());
        assertTrue(AiConfig.of(Map.of("AI_MODE", "mock", "AI_BASE_URL", "not-a-url",
                "AI_MODEL", "missing", "MCP_SERVER_URL", "also-invalid")).problem().isEmpty());
    }

    @Test
    void configurationDescriptionDoesNotExposeUrlCredentialsOrTokens() {
        AiConfig config = AiConfig.of(Map.of(
                "SMART_MUSEUM_ENV", "dev",
                "AI_MODE", "ollama",
                "AI_BASE_URL", "https://user:secret@provider.example.test/v1?token=provider-token",
                "AI_MODEL", "model-id",
                "MCP_SERVER_URL", "https://user:secret@mcp.example.test/api?token=mcp-token"));

        assertFalse(config.describe().contains("secret"));
        assertFalse(config.describe().contains("provider-token"));
        assertFalse(config.describe().contains("mcp-token"));
        assertTrue(config.describe().contains("https://provider.example.test"));
    }

    @Test
    void providerRequestTimeoutIsFiniteAndBounded() {
        assertTrue(AiConfig.TIMEOUT.compareTo(Duration.ZERO) > 0);
        assertTrue(AiConfig.TIMEOUT.compareTo(Duration.ofSeconds(30)) <= 0);
    }
}
