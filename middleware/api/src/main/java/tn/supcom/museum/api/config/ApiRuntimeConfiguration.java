package tn.supcom.museum.api.config;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import tn.supcom.museum.api.service.InternalTls;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

@ApplicationScoped
public class ApiRuntimeConfiguration {
    void onStart(@Observes @Initialized(ApplicationScoped.class) Object initialized) { validate(); }
    static void validate() { validate(System::getenv); }
    static void validate(Function<String, String> env) {
        String profile = required(env, "SMART_MUSEUM_ENV").toLowerCase(Locale.ROOT);
        if (!Set.of("dev", "prod").contains(profile)) throw new IllegalStateException("SMART_MUSEUM_ENV must be dev or prod");
        boolean https = endpoint(required(env, "CORE_SERVICE_URL"), "CORE_SERVICE_URL", profile);
        https |= endpoint(required(env, "IAM_SERVICE_URL"), "IAM_SERVICE_URL", profile);
        internalTrust(env, profile, https);
        if (required(env, "INTER_SERVICE_TOKEN").length() < 32) throw new IllegalStateException("INTER_SERVICE_TOKEN must contain at least 32 characters");
        if (required(env, "INGEST_SERVICE_TOKEN").length() < 32) throw new IllegalStateException("INGEST_SERVICE_TOKEN must contain at least 32 characters");
        controlToken(env, profile);
        boolean found = false;
        for (String item : required(env, "CORS_ALLOWED_ORIGINS").split(",")) {
            String origin = item.trim();
            URI uri;
            try { uri = URI.create(origin); } catch (IllegalArgumentException e) { throw new IllegalStateException("CORS_ALLOWED_ORIGINS contains an invalid origin", e); }
            if (origin.isEmpty() || uri.getHost() == null || uri.getScheme() == null
                    || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    || (uri.getRawPath() != null && !uri.getRawPath().isEmpty()) || uri.getRawQuery() != null || uri.getRawFragment() != null)
                throw new IllegalStateException("CORS_ALLOWED_ORIGINS must contain HTTP(S) origins without paths");
            if (profile.equals("prod") && !"https".equalsIgnoreCase(uri.getScheme())) throw new IllegalStateException("PROD CORS origins must use HTTPS");
            found = true;
        }
        if (!found) throw new IllegalStateException("CORS_ALLOWED_ORIGINS must contain at least one origin");
    }
    /**
     * PROD calls CORE and IAM over HTTPS and must trust only the internal certificate: the file named by
     * INTERNAL_TLS_CA_CERT is required and must load. In DEV it is optional but checked when set.
     */
    private static void internalTrust(Function<String, String> env, String profile, boolean https) {
        var path = InternalTls.configuredPath(env);
        if (path.isEmpty()) {
            if (profile.equals("prod") && https)
                throw new IllegalStateException(InternalTls.CA_CERT_VARIABLE + " must name the internal CA certificate in PROD");
            return;
        }
        InternalTls.load(path.get());
    }
    /**
     * Jeton du pont de commandes : facultatif (pont inactif), mais s'il est defini il doit contenir au moins
     * 32 caracteres et differer des jetons d'ingestion et inter-services. En PROD, CONTROL_ENABLED=true l'exige.
     */
    static void controlToken(Function<String, String> env, String profile) {
        String token = env.apply("CONTROL_SERVICE_TOKEN");
        boolean enabled = "true".equalsIgnoreCase(String.valueOf(env.apply("CONTROL_ENABLED")).trim());
        if (token == null || token.isBlank()) {
            if (profile.equals("prod") && enabled)
                throw new IllegalStateException("CONTROL_SERVICE_TOKEN must be configured when CONTROL_ENABLED=true in PROD");
            return;
        }
        if (token.length() < 32) throw new IllegalStateException("CONTROL_SERVICE_TOKEN must contain at least 32 characters");
        if (token.equals(env.apply("INGEST_SERVICE_TOKEN")) || token.equals(env.apply("INTER_SERVICE_TOKEN")))
            throw new IllegalStateException("CONTROL_SERVICE_TOKEN must differ from INGEST_SERVICE_TOKEN and INTER_SERVICE_TOKEN");
    }
    /** Validates a service base URL and returns true when it uses HTTPS. */
    private static boolean endpoint(String value, String name, String profile) {
        URI uri;
        try { uri = URI.create(value); } catch (IllegalArgumentException e) { throw new IllegalStateException(name + " must be a valid service URL", e); }
        if (uri.getHost() == null || uri.getScheme() == null || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getRawQuery() != null || uri.getRawFragment() != null)
            throw new IllegalStateException(name + " must be an HTTP(S) base URL without query or fragment");
        if (profile.equals("prod") && !"https".equalsIgnoreCase(uri.getScheme())) throw new IllegalStateException(name + " must use HTTPS in PROD");
        return "https".equalsIgnoreCase(uri.getScheme());
    }
    private static String required(Function<String, String> env, String name) { String value = env.apply(name); if (value == null || value.isBlank()) throw new IllegalStateException(name + " must be configured"); return value.trim(); }
}
