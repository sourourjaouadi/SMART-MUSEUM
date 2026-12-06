/*
 * Module  : AiChatResponse
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import java.util.List;

/** Reponse de l'assistant : texte, outils MCP utilises, guides cites, mode (ollama, openai, mock). */
public class AiChatResponse {
    public String answer;
    public List<String> toolsUsed;
    public List<String> sources;
    public List<GuidanceIndex.Hit> sourceReferences = List.of();
    public String mode;
    public String conversationId;

    public AiChatResponse() { }

    public AiChatResponse(String answer, List<String> toolsUsed, List<String> sources, String mode, String conversationId) {
        this(answer, toolsUsed, sources, mode, conversationId, List.of());
    }

    public AiChatResponse(String answer, List<String> toolsUsed, List<String> sources, String mode, String conversationId,
                          List<GuidanceIndex.Hit> sourceReferences) {
        this.answer = answer;
        this.toolsUsed = toolsUsed;
        this.sources = sources;
        this.sourceReferences = sourceReferences;
        this.mode = mode;
        this.conversationId = conversationId;
    }
}
