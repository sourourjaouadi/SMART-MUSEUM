package tn.supcom.museum.api.ai;

import java.util.List;

/** Public conversation history containing only user and assistant text. */
public class AiConversationDetail {
    public String conversationId = "";
    public String title = "";
    public String createdAt = "";
    public String lastActivity = "";
    public List<AiConversationMessage> messages = List.of();

    public AiConversationDetail() { }

    public AiConversationDetail(String conversationId, String title, String createdAt, String lastActivity,
                                List<AiConversationMessage> messages) {
        this.conversationId = conversationId;
        this.title = title == null ? "" : title;
        this.createdAt = createdAt;
        this.lastActivity = lastActivity;
        this.messages = messages == null ? List.of() : List.copyOf(messages);
    }

    public AiConversationDetail(String conversationId, String createdAt, String lastActivity,
                                List<AiConversationMessage> messages) {
        this(conversationId, "", createdAt, lastActivity, messages);
    }
}
