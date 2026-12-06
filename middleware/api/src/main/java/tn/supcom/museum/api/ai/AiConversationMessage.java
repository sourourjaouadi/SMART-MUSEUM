package tn.supcom.museum.api.ai;

import java.util.List;

/** A user-visible conversation message and, for assistant turns, their cited sources. */
public class AiConversationMessage {
    public String role = "";
    public String content = "";
    public List<String> sources = List.of();
    public List<GuidanceIndex.Hit> sourceReferences = List.of();

    public AiConversationMessage() { }

    public AiConversationMessage(String role, String content) {
        this(role, content, List.of(), List.of());
    }

    public AiConversationMessage(String role, String content, List<String> sources,
                                 List<GuidanceIndex.Hit> sourceReferences) {
        this.role = role;
        this.content = content;
        this.sources = sources == null ? List.of() : List.copyOf(sources);
        this.sourceReferences = sourceReferences == null ? List.of() : List.copyOf(sourceReferences);
    }
}
