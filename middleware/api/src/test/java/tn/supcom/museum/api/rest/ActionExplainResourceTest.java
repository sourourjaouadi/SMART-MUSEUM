package tn.supcom.museum.api.rest;

import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.ai.ActionExplainService;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.iam.model.AuthenticatedUser;
import tn.supcom.museum.iam.security.UserAuthenticated;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** POST /api/actions/{id}/explain : authentifie, ADMIN, identifiant valide, avant tout appel au service. */
class ActionExplainResourceTest {
    private final List<String> calls = new ArrayList<>();

    private ActionResource resource() {
        ActionResource r = new ActionResource();
        r.authorization = new ApiAuthorizationService();
        r.explainer = new ActionExplainService() {
            @Override public Explanation explain(AuthenticatedUser user, String proposalId) {
                calls.add(user.userId() + ":" + proposalId);
                return new Explanation(proposalId, "texte", List.of("Guide"), "mock", List.of(), "2026-12-14T10:00:00Z", "run-1");
            }
        };
        return r;
    }

    @Test
    void theEndpointIsAuthenticatedAndBoundToPost() throws Exception {
        assertNotNull(ActionResource.class.getAnnotation(UserAuthenticated.class));
        Method explain = ActionResource.class.getMethod("explain", String.class, jakarta.ws.rs.core.SecurityContext.class);
        assertNotNull(explain.getAnnotation(POST.class));
        assertEquals("/{id}/explain", explain.getAnnotation(Path.class).value());
    }

    @Test
    void onlyAnAdminWithAValidIdReachesTheService() {
        assertEquals(403, assertThrows(ApiException.class,
                () -> resource().explain("p2", ZoneAuthorizationTest.context("CLIENT", "salle-02"))).getStatus());
        assertEquals(400, assertThrows(ApiException.class,
                () -> resource().explain("../p2", ZoneAuthorizationTest.context("ADMIN"))).getStatus());
        assertTrue(calls.isEmpty(), calls.toString());

        ActionExplainService.Explanation e = resource().explain("p2", ZoneAuthorizationTest.context("ADMIN"));
        assertEquals("p2", e.proposalId());
        assertEquals(1, calls.size());
    }
}
