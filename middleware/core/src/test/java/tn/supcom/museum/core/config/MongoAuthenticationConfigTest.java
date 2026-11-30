package tn.supcom.museum.core.config;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The CORE MicroProfile Config binds MongoDB authentication to the variables written by
 * deployment/production/create-secrets.sh, with the property names of Eclipse JNoSQL 1.1
 * (MongoDBDocumentConfigurations). Empty defaults keep DEV unauthenticated.
 */
class MongoAuthenticationConfigTest {
    private static final Map<String, String> EXPECTED = Map.of(
            "jnosql.document.database", "${JNOSQL_DOCUMENT_DATABASE}",
            "jnosql.mongodb.host", "${JNOSQL_MONGODB_HOST}",
            "jnosql.mongodb.user", "${JNOSQL_MONGODB_USER:}",
            "jnosql.mongodb.password", "${JNOSQL_MONGODB_PASSWORD:}",
            "jnosql.mongodb.authentication.source", "${JNOSQL_MONGODB_AUTHENTICATION_SOURCE:}",
            "jnosql.mongodb.authentication.mechanism", "${JNOSQL_MONGODB_AUTHENTICATION_MECHANISM:}");

    @Test
    void bindsEveryMongoSettingToAnEnvironmentVariable() throws Exception {
        Properties properties = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/META-INF/microprofile-config.properties")) {
            assertNotNull(in, "META-INF/microprofile-config.properties is missing");
            properties.load(in);
        }
        EXPECTED.forEach((key, value) -> assertEquals(value, properties.getProperty(key), key));
    }

    @Test
    void containsNoCredentialValue() throws Exception {
        Properties properties = new Properties();
        try (InputStream in = getClass().getResourceAsStream("/META-INF/microprofile-config.properties")) {
            properties.load(in);
        }
        for (String key : properties.stringPropertyNames()) {
            if (key.contains("user") || key.contains("password")) {
                assertTrue(properties.getProperty(key).startsWith("${"), key + " must come from the environment");
            }
        }
    }
}
