/*
 * Module  : AiRunListener
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;
import dev.langchain4j.model.output.TokenUsage;

/**
 * Ecouteur LangChain4j enregistre sur chaque modele construit par {@link AiChatService#buildModel} : il ajoute
 * chaque appel (jetons, refus du fournisseur, erreur) a l'execution en cours sur ce fil. Il ne lit jamais le
 * contenu des messages.
 */
final class AiRunListener implements ChatModelListener {
    static final AiRunListener INSTANCE = new AiRunListener();

    private AiRunListener() {
    }

    @Override
    public void onResponse(ChatModelResponseContext context) {
        RunRecorder run = RunRecorder.CURRENT.get();
        if (run == null) return;
        ChatResponse response = context.chatResponse();
        TokenUsage usage = response == null || response.metadata() == null ? null : response.metadata().tokenUsage();
        boolean filtered = response != null && response.metadata() != null
                && response.metadata().finishReason() == FinishReason.CONTENT_FILTER;
        run.llmCall(usage == null ? null : usage.inputTokenCount(), usage == null ? null : usage.outputTokenCount(), filtered);
    }

    @Override
    public void onError(ChatModelErrorContext context) {
        RunRecorder run = RunRecorder.CURRENT.get();
        if (run != null) run.llmError(context.error());
    }
}
