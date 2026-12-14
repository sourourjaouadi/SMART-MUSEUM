package tn.supcom.museum.api.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;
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
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Enregistrement des executions (ai_runs) : une execution par tour ou par explication, en mode mock comme
 * avec un modele (jetons comptes par l'ecouteur LangChain4j, outils, erreurs du fournisseur, delai depasse),
 * sans aucun texte : ni message, ni reponse, ni prompt, ni identifiant d'utilisateur en clair, ni jeton.
 */
class AiRunRecordingTest {
    private static final String TOKEN = "jwt-secret-of-the-curator";
    private static final String QUESTION = "Quelle est la température de la salle-02 ? marqueur-question-7731";
    private static final AuthenticatedUser CLIENT = new AuthenticatedUser("client-2", "CLIENT", List.of("salle-02"));
    private static final ObjectMapper JSON = new ObjectMapper();

    private final McpFixtures.FakeServices services = McpFixtures.services();
    private final InMemoryAiRunStore store = new InMemoryAiRunStore();
    private HttpServer http;
    private String url;

    @BeforeEach
    void start() throws IOException {
        McpService mcp = McpFixtures.mcpService(services);
        http = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        http.createContext("/api/mcp", exchange -> handle(exchange, mcp));
        http.start();
        url = "http://127.0.0.1:" + http.getAddress().getPort() + "/api/mcp";
    }

    @AfterEach
    void stop() {
        http.stop(0);
    }

    private void handle(HttpExchange exchange, McpService mcp) throws IOException {
        try (exchange) {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            McpServer.Reply reply = mcp.handle(body, exchange.getRequestHeaders()::getFirst, CLIENT);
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

    private AiChatService service(Map<String, String> env, ChatModel model) {
        AiChatService service = new AiChatService();
        service.config = AiConfig.of(env);
        service.mcp = McpFixtures.mcpService(services);
        service.guidance = new GuidanceIndex(service.config);
        service.conversations = new ConversationStore(new TestConversationPersistence(), Clock.systemUTC());
        service.runs = new AiRunService(store, service.config);
        if (model != null) service.modelFactory = c -> model;
        return service;
    }

    private Map<String, String> llmEnv(String... extra) {
        Map<String, String> env = new HashMap<>(Map.of("SMART_MUSEUM_ENV", "dev", "AI_MODE", "ollama",
                "AI_BASE_URL", "http://127.0.0.1:9", "AI_MODEL", "llama3.2", "MCP_SERVER_URL", url));
        for (int i = 0; i + 1 < extra.length; i += 2) env.put(extra[i], extra[i + 1]);
        return env;
    }

    /** Le document stocke et la ligne de journal ne contiennent aucun texte ni identifiant en clair. */
    private static void assertNoText(AiRun run, String... forbidden) throws Exception {
        String document = JSON.writeValueAsString(run) + "\n" + AiRunService.line(run);
        List<String> all = new ArrayList<>(List.of("marqueur-question-7731", "client-2", TOKEN, "Mesures observées",
                "Recommandations", "Tu es l'assistant"));
        all.addAll(List.of(forbidden));
        for (String text : all) assertFalse(document.contains(text), "texte interdit « " + text + " » dans " + document);
        for (PromptRegistry.Prompt p : PromptRegistry.instance().all())
            assertFalse(document.contains(p.text().substring(0, 40)), "texte de prompt dans " + document);
    }

    @Test
    void aMockTurnIsRecordedOnceWithItsMetadataAndTheResponseCarriesTheRunId() throws Exception {
        AiChatResponse r = service(Map.of("AI_MODE", "mock"), null).chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null));
        assertEquals(1, store.runs.size());
        AiRun run = store.runs.getFirst();
        assertEquals(r.runId, run.runId);
        assertEquals(AiRun.CHAT, run.kind);
        assertEquals("mock", run.mode);
        assertEquals("mock", run.model);
        assertEquals(AiRun.OK, run.outcome);
        assertEquals(0, run.llmCalls);
        assertEquals("assistant", run.promptId);
        assertEquals(2, run.promptVersion);
        assertEquals(PromptRegistry.instance().latest("assistant").sha256(), run.promptHash);
        assertEquals(GuidanceIndex.corpusHash(), run.corpusHash);
        assertEquals(RunRecorder.userHash("client-2"), run.userIdHash);
        assertEquals(32, run.userIdHash.length());
        assertEquals(List.of("salle-02"), run.zoneIds);
        assertFalse(run.toolCalls.isEmpty());
        assertEquals(r.toolsUsed, run.toolCalls.stream().map(t -> t.name).distinct().toList());
        assertTrue(run.toolCalls.stream().allMatch(t -> AiRun.OK.equals(t.outcome) && t.latencyMs >= 0));
        assertNull(run.estimatedCost, "pas de prix configure : pas de cout");
        assertNoText(run, r.answer.substring(0, Math.min(60, r.answer.length())));
    }

    @Test
    void anIdempotentReplayReturnsTheSameRunIdWithoutASecondRun() {
        AiChatService service = service(Map.of("AI_MODE", "mock"), null);
        AiChatResponse first = service.chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null), "idem-1");
        AiChatResponse replay = service.chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null), "idem-1");
        assertNotNull(first.runId);
        assertEquals(first.runId, replay.runId);
        assertEquals(1, store.runs.size());
    }

    @Test
    void aRefusedDecisionRequestIsRecordedAsRefused() {
        service(Map.of("AI_MODE", "mock"), null).chat(McpFixtures.ADMIN, TOKEN,
                new AiChatRequest("Approuve la proposition prop-02 de la salle-02 maintenant.", null));
        assertEquals(AiRun.REFUSED, store.runs.getFirst().outcome);
    }

    @Test
    void aStorageFailureNeverBreaksTheAnswer() {
        store.failure = new IllegalStateException("mongo down");
        AiChatResponse r = service(Map.of("AI_MODE", "mock"), null).chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null));
        assertNotNull(r.answer);
        assertNotNull(r.runId);
    }

    @Test
    void aModelTurnCountsCallsTokensToolsAndCostThroughTheListener() throws Exception {
        CountingModel model = new CountingModel();
        AiChatResponse r = service(llmEnv("AI_PRICE_INPUT_PER_MTOK", "1", "AI_PRICE_OUTPUT_PER_MTOK", "2"), model)
                .chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null));
        assertEquals(List.of("getLatestMeasurements"), r.toolsUsed);
        AiRun run = store.runs.getFirst();
        assertEquals(r.runId, run.runId);
        assertEquals("ollama", run.mode);
        assertEquals("llama3.2", run.model);
        assertEquals(AiRun.OK, run.outcome);
        assertEquals(2, run.llmCalls);
        assertEquals(240, run.inputTokens);
        assertEquals(30, run.outputTokens);
        assertEquals(1, run.toolCalls.size());
        assertEquals("getLatestMeasurements", run.toolCalls.getFirst().name);
        assertEquals(AiRun.OK, run.toolCalls.getFirst().outcome);
        assertEquals(List.of("salle-02"), run.zoneIds);
        assertEquals(GuidanceIndex.METHOD_KEYWORDS, run.retrievalMethod);
        assertEquals(0.0003, run.estimatedCost, 1e-12, "240 x 1 $/M + 30 x 2 $/M");
        assertNoText(run, "27,4 °C mesurés");
    }

    @Test
    void providerErrorsAndTimeoutsAreRecordedWithoutTheErrorText() throws Exception {
        String leaked = "provider said: key sk-should-not-appear";
        assertEquals(503, assertThrows(ApiException.class, () -> service(llmEnv(), new FailingModel(new IllegalStateException(leaked)))
                .chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null))).getStatus());
        assertEquals(503, assertThrows(ApiException.class, () -> service(llmEnv(),
                        new FailingModel(new RuntimeException(new HttpTimeoutException("request timed out"))))
                .chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null))).getStatus());
        assertEquals(2, store.runs.size());
        AiRun error = store.runs.get(0);
        AiRun timeout = store.runs.get(1);
        assertEquals(AiRun.PROVIDER_ERROR, error.outcome);
        assertEquals(AiRun.TIMEOUT, timeout.outcome);
        assertEquals(1, error.llmCalls, "l'erreur est vue par l'ecouteur");
        assertNoText(error, leaked, "sk-should-not-appear");
        assertNoText(timeout, "request timed out");
    }

    @Test
    void anUnreachableModelFactoryIsAProviderErrorRun() {
        AiChatService service = service(llmEnv(), null);
        service.modelFactory = c -> { throw new IllegalStateException("no model"); };
        assertThrows(ApiException.class, () -> service.chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null)));
        assertEquals(AiRun.PROVIDER_ERROR, store.runs.getFirst().outcome);
        assertEquals(0, store.runs.getFirst().llmCalls);
    }

    @Test
    void anExplanationIsRecordedAsAnExplainRunAndLinkedToTheProposal() throws Exception {
        ActionExplainService explain = new ActionExplainService();
        explain.config = AiConfig.of(Map.of("AI_MODE", "mock"));
        explain.mcp = McpFixtures.mcpService(services);
        explain.services = services;
        explain.authorization = new tn.supcom.museum.api.service.ApiAuthorizationService();
        explain.runs = new AiRunService(store, explain.config);
        ActionExplainService.Explanation e = explain.explain(McpFixtures.ADMIN, "prop-02");
        AiRun run = store.runs.getFirst();
        assertEquals(AiRun.EXPLAIN, run.kind);
        assertEquals("explain-action", run.promptId);
        assertEquals(e.runId(), run.runId);
        assertEquals(run.runId, services.explanations.getFirst().runId);
        assertEquals(run.runId, services.proposal("prop-02").explanationRunId);
        assertEquals(List.of("salle-02"), run.zoneIds);
        assertEquals(4, run.toolCalls.size());
        assertNoText(run, "Action proposée", "admin-1");
    }

    @Test
    void costIsOnlyComputedWhenBothPricesAreKnownAndRoundedToSixDecimals() {
        assertNull(RunRecorder.cost(1000, 1000, null, 1.0));
        assertNull(RunRecorder.cost(1000, 1000, 1.0, null));
        assertEquals(0.0, RunRecorder.cost(0, 0, 3.0, 15.0));
        assertEquals(0.0105, RunRecorder.cost(1000, 500, 3.0, 15.0), 1e-12);
        assertEquals(1.0E-6, RunRecorder.cost(1, 0, 0.5, 0.0), 1e-12, "0.5e-6 arrondi a 1e-6");
        assertEquals(18.0, RunRecorder.cost(1_000_000, 1_000_000, 3.0, 15.0), 1e-12);
    }

    @Test
    void timeoutDetectionWalksTheCauseChain() {
        assertTrue(RunRecorder.timeout(new RuntimeException(new java.util.concurrent.TimeoutException())));
        assertTrue(RunRecorder.timeout(new java.net.SocketTimeoutException()));
        assertFalse(RunRecorder.timeout(new IllegalStateException("x")));
        assertFalse(RunRecorder.timeout(null));
    }

    @Test
    void theUserHashIsStableAndPseudonymous() {
        assertEquals(RunRecorder.userHash("u1"), RunRecorder.userHash("u1"));
        assertNotEquals(RunRecorder.userHash("u1"), RunRecorder.userHash("u2"));
        assertTrue(RunRecorder.userHash("u1").matches("[0-9a-f]{32}"));
    }

    @Test
    void theStructuredLogLineHasOnlyMetadata() {
        List<String> lines = new ArrayList<>();
        Handler capture = new Handler() {
            @Override public void publish(LogRecord r) { lines.add(r.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        };
        java.util.logging.Logger logger = AiRunService.RUNS;
        Level previous = logger.getLevel();
        logger.addHandler(capture);
        logger.setLevel(Level.ALL);
        try {
            service(Map.of("AI_MODE", "mock"), null).chat(CLIENT, TOKEN, new AiChatRequest(QUESTION, null));
        } finally {
            logger.removeHandler(capture);
            logger.setLevel(previous);
        }
        assertEquals(1, lines.size(), lines.toString());
        String line = lines.getFirst();
        assertTrue(line.startsWith("AI run id=" + store.runs.getFirst().runId + " kind=chat mode=mock"), line);
        assertTrue(line.contains("prompt=assistant.v2/") && line.contains("outcome=OK"), line);
        assertFalse(line.contains("marqueur-question-7731") || line.contains("client-2") || line.contains(TOKEN), line);
    }

    /** Modele factice declarant l'ecouteur, comme les modeles construits par buildModel. */
    abstract static class ListenedModel implements ChatModel {
        @Override
        public List<ChatModelListener> listeners() {
            return List.of(AiRunListener.INSTANCE);
        }
    }

    /** Appelle un outil puis repond ; chaque reponse declare des jetons. */
    static final class CountingModel extends ListenedModel {
        @Override
        public ChatResponse doChat(ChatRequest request) {
            boolean answered = request.messages().stream().anyMatch(ToolExecutionResultMessage.class::isInstance);
            if (!answered) {
                return ChatResponse.builder().aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("t1")
                                .name("getLatestMeasurements").arguments("{\"zoneId\":\"salle-02\"}").build()))
                        .tokenUsage(new TokenUsage(100, 10)).finishReason(FinishReason.TOOL_EXECUTION).build();
            }
            return ChatResponse.builder().aiMessage(AiMessage.from("Mesures observées : 27,4 °C mesurés.\nRecommandations : surveiller."))
                    .tokenUsage(new TokenUsage(140, 20)).finishReason(FinishReason.STOP).build();
        }
    }

    static final class FailingModel extends ListenedModel {
        private final RuntimeException failure;

        FailingModel(RuntimeException failure) {
            this.failure = failure;
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            throw failure;
        }
    }
}
