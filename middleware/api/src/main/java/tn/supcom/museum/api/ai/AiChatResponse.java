/*
 * Module  : AiChatResponse
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import java.util.List;

/** Reponse de l'assistant : texte, outils MCP utilises, guides cites, mode (ollama, openai, gemini, mock). */
public class AiChatResponse {
    public String answer = "";
    public List<String> toolsUsed = List.of();
    public List<String> sources = List.of();
    public List<GuidanceIndex.Hit> sourceReferences = List.of();
    public String mode = "";
    public String conversationId = "";
    /** Identifiant de l'execution enregistree (ai_runs), a utiliser pour POST /api/ai/feedback. */
    public String runId;

    public AiChatResponse() { }

    public AiChatResponse(String answer, List<String> toolsUsed, List<String> sources, String mode, String conversationId) {
        this(answer, toolsUsed, sources, mode, conversationId, List.of());
    }

    public AiChatResponse(String answer, List<String> toolsUsed, List<String> sources, String mode, String conversationId,
                          List<GuidanceIndex.Hit> sourceReferences) {
        this.answer = answer == null ? "" : answer;
        this.toolsUsed = toolsUsed == null ? List.of() : List.copyOf(toolsUsed);
        this.sources = sources == null ? List.of() : List.copyOf(sources);
        this.sourceReferences = sourceReferences == null ? List.of() : List.copyOf(sourceReferences);
        this.mode = mode == null ? "" : mode;
        this.conversationId = conversationId == null ? "" : conversationId;
    }
}
