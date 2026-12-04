/*
 * Module  : McpLangChain4jInteropTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.mcp.client.DefaultMcpClient;
import dev.langchain4j.mcp.client.McpClient;
import dev.langchain4j.mcp.client.transport.http.StreamableHttpMcpTransport;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.service.tool.ToolExecutionResult;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.mcp.McpFixtures;
import tn.supcom.museum.api.mcp.McpServer;
import tn.supcom.museum.api.mcp.McpService;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Le vrai client MCP de LangChain4j (transport Streamable HTTP) contre notre serveur MCP expose sur
 * 127.0.0.1 par un serveur HTTP de test : negociation du protocole, tools/list, tools/call, jeton
 * transmis. Puis la chaine complete de l'assistant (AiServices + McpToolProvider) avec un modele
 * factice qui demande des outils : aucun vrai modele, aucun acces Internet.
 */
class McpLangChain4jInteropTest {
    private static final String TOKEN = "jwt-of-the-client";
    private HttpServer http;
    private String url;
    private final AtomicReference<String> seenVersion = new AtomicReference<>();

    @BeforeEach
    void start() throws IOException {
        McpService mcp = McpFixtures.mcpService();
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/mcp", exchange -> handle(exchange, mcp));
        http.start();
        url = "http://127.0.0.1:" + http.getAddress().getPort() + "/api/mcp";
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    /** Equivalent du filtre JWT + McpResource : sans le bon jeton, 401. */
    private void handle(HttpExchange exchange, McpService mcp) throws IOException {
        try (exchange) {
            if (!"POST".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (exchange.getRequestHeaders().getFirst("MCP-Protocol-Version") != null)
                seenVersion.set(exchange.getRequestHeaders().getFirst("MCP-Protocol-Version"));
            McpServer.Reply reply = mcp.handle(body, exchange.getRequestHeaders()::getFirst, McpFixtures.CLIENT_SALLE_01);
            reply.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
            if (reply.body() == null) {
                exchange.sendResponseHeaders(reply.status(), -1);
                return;
            }
            byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(reply.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }

    private McpClient client(String token) {
        return new DefaultMcpClient.Builder().key("test").transport(StreamableHttpMcpTransport.builder().url(url)
                        .customHeaders(Map.of("Authorization", "Bearer " + token)).timeout(Duration.ofSeconds(10)).build())
                .initializationTimeout(Duration.ofSeconds(10)).toolExecutionTimeout(Duration.ofSeconds(10)).build();
    }

    @Test
    void langChain4jClientListsAndCallsOurToolsWithTheUserScope() throws Exception {
        try (McpClient client = client(TOKEN)) {
            List<String> names = client.listTools().stream().map(ToolSpecification::name).toList();
            assertTrue(names.containsAll(List.of("listMyZones", "getLatestMeasurements", "searchApprovedGuidance")), names.toString());

            ToolExecutionResult ok = client.executeTool(ToolExecutionRequest.builder().id("1").name("getLatestMeasurements")
                    .arguments("{\"zoneId\":\"salle-01\"}").build());
            assertFalse(ok.isError());
            assertTrue(ok.resultText().contains("21.4"), ok.resultText());

            // LangChain4j raises our isError result as McpApplicationErrorException, carrying the server's message.
            RuntimeException denied = assertThrows(RuntimeException.class, () -> client.executeTool(ToolExecutionRequest.builder()
                    .id("2").name("getLatestMeasurements").arguments("{\"zoneId\":\"salle-02\"}").build()));
            assertEquals("McpApplicationErrorException", denied.getClass().getSimpleName());
            assertTrue(denied.getMessage().contains("Accès à cette zone non autorisé"), denied.getMessage());
        }
        assertTrue(McpServer.SUPPORTED.contains(seenVersion.get()), "negotiated " + seenVersion.get());
    }

    @Test
    void assistantChainUsesMcpToolsAndReportsToolsAndSources() {
        AiChatService service = new AiChatService();
        service.config = AiConfig.of(Map.of("AI_MODE", "ollama", "AI_BASE_URL", "http://127.0.0.1:9", "AI_MODEL", "llama3.2",
                "MCP_SERVER_URL", url));
        service.mcp = McpFixtures.mcpService();
        service.modelFactory = c -> new ScriptedModel();

        AiChatResponse r = service.chat(McpFixtures.CLIENT_SALLE_01, TOKEN, new AiChatRequest("Comment est le climat en salle-01 ?", "c1"));
        assertEquals("ollama", r.mode);
        assertEquals(List.of("getLatestMeasurements", "searchApprovedGuidance"), r.toolsUsed);
        assertEquals(List.of("Guide température et humidité relative"), r.sources);
        assertTrue(r.answer.startsWith("Mesures observées"), r.answer);
        assertTrue(r.answer.contains("21.4"), "the model saw the tool result: " + r.answer);

        // A refused token never reaches the tools: the assistant answers 503, not data.
        assertEquals(503, assertThrows(ApiException.class,
                () -> service.chat(McpFixtures.CLIENT_SALLE_01, "forged", new AiChatRequest("salle-01 ?", "c2"))).getStatus());
    }

    /** Modele factice : demande deux outils, puis repond avec ce que les outils ont renvoye. */
    static final class ScriptedModel implements ChatModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            List<ChatMessage> messages = request.messages();
            ChatMessage last = messages.getLast();
            if (!(last instanceof ToolExecutionResultMessage)) {
                return ChatResponse.builder().aiMessage(AiMessage.from(
                        ToolExecutionRequest.builder().id("a").name("getLatestMeasurements").arguments("{\"zoneId\":\"salle-01\"}").build(),
                        ToolExecutionRequest.builder().id("b").name("searchApprovedGuidance").arguments("{\"query\":\"humidité relative\",\"topK\":1}").build()))
                        .build();
            }
            String observed = messages.stream().filter(m -> m instanceof ToolExecutionResultMessage)
                    .map(m -> ((ToolExecutionResultMessage) m).text()).filter(t -> t.contains("measurements")).findFirst().orElse("?");
            String value = observed.contains("21.4") ? "21.4" : "inconnue";
            return ChatResponse.builder().aiMessage(AiMessage.from("Mesures observées : température " + value
                    + " °C en salle-01.\nRecommandations : garder une humidité relative stable (Source : Guide température et humidité relative).")).build();
        }
    }
}
