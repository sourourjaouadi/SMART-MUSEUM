/*
 * Module  : AiMcpSecurityBindingTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import jakarta.ws.rs.Path;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.mcp.McpResource;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Sans jeton, {@code /api/mcp} et {@code /api/ai/chat} repondent 401 : les deux ressources sont liees
 * au filtre {@code UserAuthenticationFilter} par {@link UserAuthenticated} (meme principe que
 * SecurityBindingTest).
 */
class AiMcpSecurityBindingTest {
    @Test
    void mcpAndAssistantEndpointsRequireAValidUserToken() throws Exception {
        assertNotNull(McpResource.class.getAnnotation(UserAuthenticated.class));
        assertEquals("/mcp", McpResource.class.getAnnotation(Path.class).value());
        assertNotNull(AiChatResource.class.getAnnotation(UserAuthenticated.class));
        assertEquals("/ai", AiChatResource.class.getAnnotation(Path.class).value());
        Method chat = AiChatResource.class.getMethod("chat", AiChatRequest.class,
                jakarta.ws.rs.core.HttpHeaders.class, jakarta.ws.rs.core.SecurityContext.class);
        assertEquals("/chat", chat.getAnnotation(Path.class).value());
        assertNotNull(chat.getAnnotation(jakarta.ws.rs.POST.class));
    }

    @Test
    void noWriteToolIsExposed() {
        // Phase 4 : une seule exception, requestClimateAction, qui ne fait que demander une proposition PENDING
        // (annotee readOnlyHint=false) ; aucun outil ne decide, n'execute ni n'arrete une action.
        for (var tool : new tn.supcom.museum.api.mcp.McpToolRegistry().all()) {
            String name = tool.name();
            if ("requestClimateAction".equals(name)) {
                assertFalse(tool.readOnly(), name);
                continue;
            }
            assertTrue(tool.readOnly(), name);
            assertTrue(name.startsWith("list") || name.startsWith("get") || name.startsWith("search"), name);
        }
    }
}
