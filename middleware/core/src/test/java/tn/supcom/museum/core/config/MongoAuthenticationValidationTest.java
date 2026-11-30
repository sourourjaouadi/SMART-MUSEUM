package tn.supcom.museum.core.config;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** MongoDB authentication settings checked by RuntimeConfiguration at startup (no real credential is used). */
class MongoAuthenticationValidationTest {
    private static Map<String, String> credentials() {
        Map<String, String> env = new HashMap<>();
        env.put("JNOSQL_MONGODB_USER", "smartmuseum");
        env.put("JNOSQL_MONGODB_PASSWORD", "test-only-not-a-real-password");
        env.put("JNOSQL_MONGODB_AUTHENTICATION_SOURCE", "smart_museum_prod");
        env.put("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM", "SCRAM-SHA-256");
        return env;
    }

    @Test
    void productionAcceptsTheCredentialsWrittenByCreateSecrets() {
        assertDoesNotThrow(() -> RuntimeConfiguration.mongoAuthentication(credentials()::get, "prod"));
    }

    @Test
    void productionRequiresAuthentication() {
        assertThrows(IllegalStateException.class, () -> RuntimeConfiguration.mongoAuthentication(Map.<String, String>of()::get, "prod"));
    }

    @Test
    void developmentStaysUnauthenticatedByDefault() {
        assertDoesNotThrow(() -> RuntimeConfiguration.mongoAuthentication(Map.<String, String>of()::get, "dev"));
    }

    @Test
    void refusesAPartialCredentialSet() {
        for (String missing : new String[] {"JNOSQL_MONGODB_PASSWORD", "JNOSQL_MONGODB_AUTHENTICATION_SOURCE"}) {
            Map<String, String> env = credentials();
            env.remove(missing);
            assertThrows(IllegalStateException.class, () -> RuntimeConfiguration.mongoAuthentication(env::get, "prod"), missing);
            assertThrows(IllegalStateException.class, () -> RuntimeConfiguration.mongoAuthentication(env::get, "dev"), missing);
        }
    }

    @Test
    void acceptsOnlyScramMechanisms() {
        Map<String, String> env = credentials();
        env.put("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM", "PLAIN");
        assertThrows(IllegalStateException.class, () -> RuntimeConfiguration.mongoAuthentication(env::get, "prod"));
        env.remove("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM");
        assertDoesNotThrow(() -> RuntimeConfiguration.mongoAuthentication(env::get, "prod"));
    }
}
