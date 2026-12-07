/*
 * Module  : UserAuthenticationFilterTest
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-06
 * Version : 1.0
 *
 * Executes the real JWT request filter: a missing, malformed or rejected bearer token must abort
 * with 401 before any IAM lookup, and a valid token must install the persisted principal.
 *
 * The Jakarta REST API is a provided dependency and the unit-test classpath has no JAX-RS runtime,
 * so a tiny recording RuntimeDelegate supplies ResponseBuilder/Response objects. No production code
 * is changed for this test and no extra dependency is added.
 */
package tn.supcom.museum.iam.security;

import jakarta.ws.rs.SeBootstrap;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Application;
import jakarta.ws.rs.core.CacheControl;
import jakarta.ws.rs.core.EntityPart;
import jakarta.ws.rs.core.EntityTag;
import jakarta.ws.rs.core.Link;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.MultivaluedMap;
import jakarta.ws.rs.core.NewCookie;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import jakarta.ws.rs.core.UriBuilder;
import jakarta.ws.rs.core.Variant;
import jakarta.ws.rs.ext.RuntimeDelegate;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.error.ErrorResponse;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.lang.annotation.Annotation;
import java.lang.reflect.Proxy;
import java.net.URI;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.*;

class UserAuthenticationFilterTest {
    private static final RecordingRuntime RUNTIME = new RecordingRuntime();
    private static RuntimeDelegate previousRuntime;

    private final FakeAuthentication authentication = new FakeAuthentication();
    private final UserAuthenticationFilter filter = new UserAuthenticationFilter();

    @BeforeAll
    static void installJaxRsRuntime() {
        try {
            previousRuntime = RuntimeDelegate.getInstance();
        } catch (RuntimeException e) {
            previousRuntime = null;
        }
        RuntimeDelegate.setInstance(RUNTIME);
    }

    @AfterAll
    static void removeJaxRsRuntime() {
        RuntimeDelegate.setInstance(previousRuntime);
    }

    @BeforeEach
    void reset() {
        filter.authentication = authentication;
        RUNTIME.reset();
    }

    @Test
    void requestsWithoutAWellFormedBearerTokenAreRejectedBeforeTheBackendIsCalled() {
        for (String header : new String[] {null, "", "Basic abc", "Bearer", "Bearer ", "Bearer two words"}) {
            Request request = new Request(header);

            filter.filter(request.proxy());

            assertTrue(request.abortCalled, "missing 401 for header: " + header);
            assertEquals(401, RUNTIME.builder.status);
            assertEquals(MediaType.APPLICATION_JSON_TYPE, RUNTIME.builder.type);
            ErrorResponse error = (ErrorResponse) RUNTIME.builder.entity;
            assertEquals("UNAUTHORIZED", error.error);
            assertEquals("Invalid or expired access token", error.message);
            assertNull(request.securityContext, "no principal may be installed for: " + header);
        }
        assertEquals(0, authentication.calls, "the filter must reject before calling IAM");
    }

    @Test
    void aValidTokenInstallsThePersistedPrincipalAndItsRole() {
        AuthenticatedUser user = new AuthenticatedUser("client-1", "CLIENT", List.of("salle-01"));
        authentication.user = user;
        Request request = new Request("Bearer signed-user-token");

        filter.filter(request.proxy());

        assertFalse(request.abortCalled);
        assertEquals(1, authentication.calls);
        assertEquals("signed-user-token", authentication.lastToken);
        assertNotNull(request.securityContext);
        assertEquals(user, request.securityContext.getUserPrincipal());
        assertTrue(request.securityContext.isUserInRole("CLIENT"));
        assertFalse(request.securityContext.isUserInRole("ADMIN"));
        assertEquals("Bearer", request.securityContext.getAuthenticationScheme());
    }

    @Test
    void anExpiredOrForgedTokenIsRejectedWith401AndNoPrincipal() {
        authentication.failure = ApiException.unauthorized("Invalid or expired access token");
        Request request = new Request("Bearer expired-token");

        filter.filter(request.proxy());

        assertTrue(request.abortCalled);
        assertEquals(401, RUNTIME.builder.status);
        assertNull(request.securityContext);
        assertEquals(1, authentication.calls);
    }

    @Test
    void anIdentityBackendFailureKeepsItsStatusWithoutInstallingAPrincipal() {
        authentication.failure = new ApiException(503, "SERVICE_UNAVAILABLE", "IAM unavailable");
        Request request = new Request("Bearer valid-looking-token");

        filter.filter(request.proxy());

        assertTrue(request.abortCalled);
        assertEquals(503, RUNTIME.builder.status);
        assertEquals("SERVICE_UNAVAILABLE", ((ErrorResponse) RUNTIME.builder.entity).error);
        assertNull(request.securityContext);
    }

    // ---- test doubles ---------------------------------------------------------------------------

    private static final class FakeAuthentication extends InternalServiceClient {
        int calls;
        String lastToken;
        AuthenticatedUser user;
        ApiException failure;

        @Override
        public AuthenticatedUser authenticate(String token) {
            calls++;
            lastToken = token;
            if (failure != null) throw failure;
            return user;
        }
    }

    private static final class Request {
        final String authorization;
        boolean abortCalled;
        SecurityContext securityContext;

        Request(String authorization) {
            this.authorization = authorization;
        }

        ContainerRequestContext proxy() {
            return (ContainerRequestContext) Proxy.newProxyInstance(
                    ContainerRequestContext.class.getClassLoader(),
                    new Class<?>[] {ContainerRequestContext.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getHeaderString" -> "Authorization".equals(args[0]) ? authorization : null;
                        case "abortWith" -> {
                            abortCalled = true;
                            yield null;
                        }
                        case "setSecurityContext" -> {
                            securityContext = (SecurityContext) args[0];
                            yield null;
                        }
                        case "getSecurityContext" -> null;
                        case "toString" -> "test-request";
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> null;
                    });
        }
    }

    /** Minimal JAX-RS runtime used only to capture the status/type/entity of an aborted request. */
    private static final class RecordingRuntime extends RuntimeDelegate {
        private static final RuntimeDelegate.HeaderDelegate<MediaType> MEDIA_TYPE_DELEGATE =
                new RuntimeDelegate.HeaderDelegate<>() {
                    @Override
                    public MediaType fromString(String value) {
                        String[] parts = value.split("/", 2);
                        if (parts.length != 2) throw new IllegalArgumentException("Invalid media type: " + value);
                        return new MediaType(parts[0], parts[1]);
                    }

                    @Override
                    public String toString(MediaType value) {
                        return value.toString();
                    }
                };

        RecordingBuilder builder;

        void reset() {
            builder = null;
        }

        @Override
        public UriBuilder createUriBuilder() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Response.ResponseBuilder createResponseBuilder() {
            builder = new RecordingBuilder();
            return builder;
        }

        @Override
        public Variant.VariantListBuilder createVariantListBuilder() {
            throw new UnsupportedOperationException();
        }

        @Override
        public <T> T createEndpoint(Application application, Class<T> endpointType) {
            throw new UnsupportedOperationException();
        }

        @SuppressWarnings("unchecked")
        @Override
        public <T> RuntimeDelegate.HeaderDelegate<T> createHeaderDelegate(Class<T> type) {
            if (type == MediaType.class) {
                return (RuntimeDelegate.HeaderDelegate<T>) MEDIA_TYPE_DELEGATE;
            }
            throw new UnsupportedOperationException();
        }

        @Override
        public Link.Builder createLinkBuilder() {
            throw new UnsupportedOperationException();
        }

        @Override
        public SeBootstrap.Configuration.Builder createConfigurationBuilder() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<SeBootstrap.Instance> bootstrap(Application application, SeBootstrap.Configuration configuration) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<SeBootstrap.Instance> bootstrap(Class<? extends Application> applicationClass,
                                                               SeBootstrap.Configuration configuration) {
            throw new UnsupportedOperationException();
        }

        @Override
        public EntityPart.Builder createEntityPartBuilder(String name) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class RecordingBuilder extends Response.ResponseBuilder {
        int status;
        MediaType type;
        Object entity;

        @Override public Response build() { return null; }
        @Override public Response.ResponseBuilder clone() { return this; }
        @Override public Response.ResponseBuilder status(int status) { this.status = status; return this; }
        @Override public Response.ResponseBuilder status(int status, String reason) { this.status = status; return this; }
        @Override public Response.ResponseBuilder entity(Object entity) { this.entity = entity; return this; }
        @Override public Response.ResponseBuilder entity(Object entity, Annotation[] annotations) { this.entity = entity; return this; }
        @Override public Response.ResponseBuilder allow(String... methods) { return this; }
        @Override public Response.ResponseBuilder allow(Set<String> methods) { return this; }
        @Override public Response.ResponseBuilder cacheControl(CacheControl cacheControl) { return this; }
        @Override public Response.ResponseBuilder encoding(String encoding) { return this; }
        @Override public Response.ResponseBuilder header(String name, Object value) { return this; }
        @Override public Response.ResponseBuilder replaceAll(MultivaluedMap<String, Object> headers) { return this; }
        @Override public Response.ResponseBuilder language(String language) { return this; }
        @Override public Response.ResponseBuilder language(Locale language) { return this; }
        @Override public Response.ResponseBuilder type(MediaType type) { this.type = type; return this; }
        @Override public Response.ResponseBuilder type(String type) { this.type = MediaType.valueOf(type); return this; }
        @Override public Response.ResponseBuilder variant(Variant variant) { return this; }
        @Override public Response.ResponseBuilder contentLocation(URI location) { return this; }
        @Override public Response.ResponseBuilder cookie(NewCookie... cookies) { return this; }
        @Override public Response.ResponseBuilder expires(Date expires) { return this; }
        @Override public Response.ResponseBuilder lastModified(Date lastModified) { return this; }
        @Override public Response.ResponseBuilder location(URI location) { return this; }
        @Override public Response.ResponseBuilder tag(EntityTag tag) { return this; }
        @Override public Response.ResponseBuilder tag(String tag) { return this; }
        @Override public Response.ResponseBuilder variants(Variant... variants) { return this; }
        @Override public Response.ResponseBuilder variants(List<Variant> variants) { return this; }
        @Override public Response.ResponseBuilder links(Link... links) { return this; }
        @Override public Response.ResponseBuilder link(URI uri, String rel) { return this; }
        @Override public Response.ResponseBuilder link(String uri, String rel) { return this; }
    }
}
