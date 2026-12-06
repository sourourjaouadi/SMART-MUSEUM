package tn.supcom.museum.api.ai;

/** Public conversation metadata; contains no model prompts or messages. */
public class AiConversationSummary {
    public String conversationId = "";
    public String title = "";
    public String createdAt = "";
    public String lastActivity = "";

    public AiConversationSummary() { }

    public AiConversationSummary(String conversationId, String title, String createdAt, String lastActivity) {
        this.conversationId = conversationId;
        this.title = title == null ? "" : title;
        this.createdAt = createdAt;
        this.lastActivity = lastActivity;
    }

    public AiConversationSummary(String conversationId, String createdAt, String lastActivity) {
        this(conversationId, "", createdAt, lastActivity);
    }
}
