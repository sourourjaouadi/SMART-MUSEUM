/*
 * Module  : ControlTokenFilter
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.control;

import jakarta.annotation.Priority;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.ext.Provider;
import tn.supcom.museum.core.error.ErrorResponse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.function.Function;

/**
 * Jeton du pont de commandes (Node-RED -> API), en-tete X-Control-Token, compare en temps constant.
 * Refuse (401) : en-tete absent, jeton non configure ou de moins de 32 caracteres, jeton different,
 * et tout jeton egal au jeton d'ingestion ou inter-services (separation des privileges). Jamais journalise.
 */
@Provider
@ControlTokenRequired
@Priority(Priorities.AUTHENTICATION)
public class ControlTokenFilter implements ContainerRequestFilter {
    public static final String HEADER = "X-Control-Token";
    static final int MIN_LENGTH = 32;

    Function<String, String> env = System::getenv;

    @Override
    public void filter(ContainerRequestContext ctx) {
        if (!valid(env, ctx.getHeaderString(HEADER))) {
            ctx.abortWith(Response.status(401).type(MediaType.APPLICATION_JSON)
                    .entity(new ErrorResponse("UNAUTHORIZED", "Jeton de controle absent ou invalide")).build());
        }
    }

    static boolean valid(Function<String, String> env, String supplied) {
        String expected = env.apply("CONTROL_SERVICE_TOKEN");
        if (expected == null || expected.length() < MIN_LENGTH || supplied == null) return false;
        if (same(supplied, env.apply("INGEST_SERVICE_TOKEN")) || same(supplied, env.apply("INTER_SERVICE_TOKEN"))) return false;
        return same(expected, supplied);
    }

    private static boolean same(String a, String b) {
        return a != null && b != null
                && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
