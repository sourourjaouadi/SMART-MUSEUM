package tn.supcom.museum.api.config;

import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerResponseContext;
import jakarta.ws.rs.core.MultivaluedHashMap;
import jakarta.ws.rs.core.MultivaluedMap;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertTrue;

class CorsFilterTest {

    @Test
    void allowsTheChatIdempotencyHeaderForThePwa() {
        MultivaluedMap<String, Object> responseHeaders = new MultivaluedHashMap<>();
        ContainerRequestContext request = proxy(ContainerRequestContext.class, (method, args) -> {
            if ("getHeaderString".equals(method)) return "http://localhost:5173";
            if ("getMethod".equals(method)) return "POST";
            return null;
        });
        ContainerResponseContext response = proxy(ContainerResponseContext.class, (method, args) -> {
            if ("getHeaders".equals(method)) return responseHeaders;
            return null;
        });

        new CorsFilter().filter(request, response);

        assertTrue(responseHeaders.getFirst("Access-Control-Allow-Headers").toString()
                .contains("Idempotency-Key"));
    }

    private static <T> T proxy(Class<T> type, Invocation invocation) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (proxy, method, args) -> invocation.invoke(method.getName(), args)));
    }

    @FunctionalInterface
    private interface Invocation {
        Object invoke(String method, Object[] args);
    }
}
