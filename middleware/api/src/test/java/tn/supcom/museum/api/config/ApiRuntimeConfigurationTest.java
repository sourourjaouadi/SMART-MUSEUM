package tn.supcom.museum.api.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ApiRuntimeConfigurationTest {
    private static final String TOKEN = "a-secure-test-token-with-32-chars";

    @TempDir
    Path dir;

    private static Map<String, String> dev() {
        Map<String, String> env = new HashMap<>();
        env.put("SMART_MUSEUM_ENV", "dev");
        env.put("CORE_SERVICE_URL", "http://localhost:8080/core");
        env.put("IAM_SERVICE_URL", "http://localhost:8080/iam");
        env.put("INTER_SERVICE_TOKEN", TOKEN);
        env.put("INGEST_SERVICE_TOKEN", TOKEN);
        env.put("CORS_ALLOWED_ORIGINS", "http://localhost:5173,https://admin.smartmuseum.test");
        return env;
    }

    private static Map<String, String> prod() {
        Map<String, String> env = dev();
        env.put("SMART_MUSEUM_ENV", "prod");
        env.put("CORE_SERVICE_URL", "https://localhost:8443/core");
        env.put("IAM_SERVICE_URL", "https://localhost:8443/iam");
        env.put("CORS_ALLOWED_ORIGINS", "https://client.smartmuseum-iot.me,https://admin.smartmuseum-iot.me");
        return env;
    }

    @Test
    void developmentOverHttpNeedsNoInternalCertificate() {
        assertDoesNotThrow(() -> ApiRuntimeConfiguration.validate(dev()::get));
    }

    @Test
    void productionRequiresTheInternalCertificate() {
        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> ApiRuntimeConfiguration.validate(prod()::get));
        assertTrue(error.getMessage().contains("INTERNAL_TLS_CA_CERT"));
    }

    @Test
    void productionRejectsAnUnreadableInternalCertificate() throws Exception {
        Map<String, String> env = prod();
        env.put("INTERNAL_TLS_CA_CERT", dir.resolve("missing.crt").toString());
        assertThrows(IllegalStateException.class, () -> ApiRuntimeConfiguration.validate(env::get));
        Path invalid = Files.writeString(dir.resolve("invalid.crt"), "not a certificate", StandardCharsets.US_ASCII);
        env.put("INTERNAL_TLS_CA_CERT", invalid.toString());
        assertThrows(IllegalStateException.class, () -> ApiRuntimeConfiguration.validate(env::get));
    }

    @Test
    void productionAcceptsTheGeneratedInternalCertificate() throws Exception {
        Map<String, String> env = prod();
        env.put("INTERNAL_TLS_CA_CERT", internalCertificate().toString());
        assertDoesNotThrow(() -> ApiRuntimeConfiguration.validate(env::get));
    }

    @Test
    void productionStillRefusesPlainHttpServices() throws Exception {
        Map<String, String> env = prod();
        env.put("INTERNAL_TLS_CA_CERT", internalCertificate().toString());
        env.put("CORE_SERVICE_URL", "http://localhost:8080/core");
        assertThrows(IllegalStateException.class, () -> ApiRuntimeConfiguration.validate(env::get));
    }

    /** Same keytool profile as deployment/production/create-secrets.sh. */
    private Path internalCertificate() throws Exception {
        Path store = dir.resolve("internal.p12");
        Path pem = dir.resolve("internal.crt");
        keytool("-genkeypair", "-alias", "internal", "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-storetype", "PKCS12",
                "-keystore", store.toString(), "-storepass", "test-only-password", "-keypass", "test-only-password");
        keytool("-exportcert", "-rfc", "-alias", "internal", "-keystore", store.toString(),
                "-storepass", "test-only-password", "-file", pem.toString());
        return pem;
    }

    private static void keytool(String... args) throws Exception {
        String executable = System.getProperty("os.name").toLowerCase().contains("win") ? "keytool.exe" : "keytool";
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", executable).toString());
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!process.waitFor(60, TimeUnit.SECONDS) || process.exitValue() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
    }

    @Test
    void controlTokenIsOptionalButStrongAndDistinct() {
        Map<String, String> env = dev();
        assertDoesNotThrow(() -> ApiRuntimeConfiguration.validate(env::get), "absent : pont inactif");
        env.put("CONTROL_SERVICE_TOKEN", "too-short");
        assertThrows(IllegalStateException.class, () -> ApiRuntimeConfiguration.validate(env::get));
        env.put("CONTROL_SERVICE_TOKEN", TOKEN);
        assertThrows(IllegalStateException.class, () -> ApiRuntimeConfiguration.validate(env::get), "egal au jeton d'ingestion");
        env.put("CONTROL_SERVICE_TOKEN", "another-secure-control-token-0123456");
        assertDoesNotThrow(() -> ApiRuntimeConfiguration.validate(env::get));
    }

    @Test
    void productionWithControlEnabledRequiresTheControlToken() {
        Map<String, String> env = new HashMap<>();
        env.put("CONTROL_ENABLED", "true");
        assertThrows(IllegalStateException.class, () -> ApiRuntimeConfiguration.controlToken(env::get, "prod"));
        assertDoesNotThrow(() -> ApiRuntimeConfiguration.controlToken(env::get, "dev"));
        env.put("CONTROL_ENABLED", "false");
        assertDoesNotThrow(() -> ApiRuntimeConfiguration.controlToken(env::get, "prod"));
    }
}
