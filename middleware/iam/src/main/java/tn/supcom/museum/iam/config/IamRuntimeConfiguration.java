package tn.supcom.museum.iam.config;

import java.util.Base64;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;

public final class IamRuntimeConfiguration {
    private IamRuntimeConfiguration() { }
    public static void validate() {
        String profile = required("SMART_MUSEUM_ENV").toLowerCase(Locale.ROOT);
        if (!profile.equals("dev") && !profile.equals("prod")) throw new IllegalStateException("SMART_MUSEUM_ENV must be dev or prod");
        String host = required("JNOSQL_MONGODB_HOST"), database = required("JNOSQL_DOCUMENT_DATABASE");
        if (profile.equals("dev") && (!(host.equalsIgnoreCase("localhost:27018") || host.equals("127.0.0.1:27018")) || !database.equals("museum_m2_sandbox")))
            throw new IllegalStateException("DEV must use the isolated MongoDB sandbox on port 27018 and database museum_m2_sandbox");
        if (profile.equals("prod") && (host.toLowerCase(Locale.ROOT).contains(":27018") || database.equalsIgnoreCase("museum_m2_sandbox") || database.equalsIgnoreCase("museum")))
            throw new IllegalStateException("PROD must not use the M2 development MongoDB sandbox or museum database");
        mongoAuthentication(System::getenv, profile);
        if (required("INTER_SERVICE_TOKEN").length() < 32) throw new IllegalStateException("INTER_SERVICE_TOKEN must contain at least 32 characters");
        byte[] key;
        try { key = Base64.getDecoder().decode(required("JWT_SIGNING_KEY_BASE64")); }
        catch (IllegalArgumentException e) { throw new IllegalStateException("JWT_SIGNING_KEY_BASE64 must be valid Base64", e); }
        if (key.length < 32) throw new IllegalStateException("JWT_SIGNING_KEY_BASE64 must decode to at least 32 bytes");
        required("JWT_ISSUER");
        long seconds;
        try { seconds = Long.parseLong(required("JWT_ACCESS_TOKEN_SECONDS")); }
        catch (NumberFormatException e) { throw new IllegalStateException("JWT_ACCESS_TOKEN_SECONDS must be an integer", e); }
        if (seconds < 60 || seconds > 3600) throw new IllegalStateException("JWT_ACCESS_TOKEN_SECONDS must be between 60 and 3600");
        int configured = count("BOOTSTRAP_ADMIN_NAME") + count("BOOTSTRAP_ADMIN_EMAIL") + count("BOOTSTRAP_ADMIN_PASSWORD");
        if (configured != 0 && configured != 3) throw new IllegalStateException("Set BOOTSTRAP_ADMIN_NAME, BOOTSTRAP_ADMIN_EMAIL, and BOOTSTRAP_ADMIN_PASSWORD together");
    }
    /**
     * MongoDB authentication (create-secrets.sh): PROD requires the user, the password and the
     * authentication database; the mechanism, when set, must be SCRAM. A partial set is refused in
     * every profile, because JNoSQL would otherwise fail later with a less precise error.
     */
    static void mongoAuthentication(Function<String, String> env, String profile) {
        boolean user = present(env, "JNOSQL_MONGODB_USER");
        boolean password = present(env, "JNOSQL_MONGODB_PASSWORD");
        boolean source = present(env, "JNOSQL_MONGODB_AUTHENTICATION_SOURCE");
        if (profile.equals("prod") && !user)
            throw new IllegalStateException("PROD requires MongoDB authentication: set JNOSQL_MONGODB_USER, JNOSQL_MONGODB_PASSWORD and JNOSQL_MONGODB_AUTHENTICATION_SOURCE");
        if ((user || password || source) && !(user && password && source))
            throw new IllegalStateException("Set JNOSQL_MONGODB_USER, JNOSQL_MONGODB_PASSWORD and JNOSQL_MONGODB_AUTHENTICATION_SOURCE together");
        String mechanism = env.apply("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM");
        if (mechanism != null && !mechanism.isBlank() && !Set.of("SCRAM-SHA-256", "SCRAM-SHA-1").contains(mechanism.trim()))
            throw new IllegalStateException("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM must be SCRAM-SHA-256 or SCRAM-SHA-1");
    }
    private static boolean present(Function<String, String> env, String name) {
        String value = env.apply(name);
        return value != null && !value.isBlank();
    }
    private static int count(String name) { return System.getenv(name) == null || System.getenv(name).isBlank() ? 0 : 1; }
    private static String required(String name) { String value = System.getenv(name); if (value == null || value.isBlank()) throw new IllegalStateException(name + " must be configured"); return value.trim(); }
}
