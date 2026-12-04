/*
 * Module  : AiChatRequest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

/** Corps de {@code POST /api/ai/chat} : message de 1 a 1000 caracteres, conversation facultative. */
public class AiChatRequest {
    public String message;
    public String conversationId;

    public AiChatRequest() { }

    public AiChatRequest(String message, String conversationId) {
        this.message = message;
        this.conversationId = conversationId;
    }
}
