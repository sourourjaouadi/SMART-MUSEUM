package tn.supcom.museum.api.ai;

/** A user-visible text message in a conversation. */
public class AiConversationMessage {
    public String role = "";
    public String content = "";

    public AiConversationMessage() { }

    public AiConversationMessage(String role, String content) {
        this.role = role;
        this.content = content;
    }
}
