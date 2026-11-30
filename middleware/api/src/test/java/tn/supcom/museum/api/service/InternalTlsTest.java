package tn.supcom.museum.api.service;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Internal HTTPS trust of the API: certificates are generated with the same keytool command as
 * deployment/production/create-secrets.sh and served by real local HTTPS servers.
 */
class InternalTlsTest {
    private static final String PASSWORD = "test-only-keystore-password";

    @TempDir
    static Path dir;

    private static Path internalPem;
    private static Path otherHostPem;
    private static HttpsServer internalServer;
    private static HttpsServer rogueServer;
    private static HttpsServer otherHostServer;

    @BeforeAll
    static void startServers() throws Exception {
        // Same certificate profile as create-secrets.sh: EC P-256, CN=localhost, SAN localhost and 127.0.0.1.
        Path internal = keyPair("internal", "CN=localhost", "SAN=dns:localhost,ip:127.0.0.1");
        internalPem = exportPem(internal, "internal");
        // A second certificate for the same names, never trusted by the API.
        Path rogue = keyPair("rogue", "CN=localhost", "SAN=dns:localhost,ip:127.0.0.1");
        // A trusted certificate issued for another host name.
        Path otherHost = keyPair("other", "CN=other.example", "SAN=dns:other.example");
        otherHostPem = exportPem(otherHost, "other");

        internalServer = server(internal);
        rogueServer = server(rogue);
        otherHostServer = server(otherHost);
    }

    @AfterAll
    static void stopServers() {
        for (HttpsServer server : new HttpsServer[] {internalServer, rogueServer, otherHostServer}) {
            if (server != null) server.stop(0);
        }
    }

    @Test
    void trustsTheInternalCertificateOverHttps() throws Exception {
        SSLContext context = InternalTls.load(internalPem);
        HttpClient client = HttpClient.newBuilder().sslContext(context).build();
        HttpResponse<String> response = client.send(
                HttpRequest.newBuilder(URI.create("https://localhost:" + port(internalServer) + "/core/health")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("{\"status\":\"UP\",\"mongo\":\"UP\"}", response.body());
    }

    @Test
    void handshakeSucceedsWithTheInternalCertificate() throws Exception {
        try (SSLSocket socket = connect(InternalTls.load(internalPem), "localhost", internalServer)) {
            socket.startHandshake();
            assertEquals("HTTPS", socket.getSSLParameters().getEndpointIdentificationAlgorithm());
        }
    }

    @Test
    void rejectsAnUntrustedCertificate() throws Exception {
        SSLContext context = InternalTls.load(internalPem);
        try (SSLSocket socket = connect(context, "localhost", rogueServer)) {
            assertThrows(SSLHandshakeException.class, socket::startHandshake);
        }
        HttpClient client = HttpClient.newBuilder().sslContext(context).build();
        HttpRequest request = HttpRequest.newBuilder(URI.create("https://localhost:" + port(rogueServer) + "/core/health")).build();
        assertThrows(SSLHandshakeException.class, () -> client.send(request, HttpResponse.BodyHandlers.ofString()));
    }

    @Test
    void doesNotTrustPublicAuthorities() {
        X509TrustManager manager = InternalTls.trustManager(internalPem);
        assertEquals(1, manager.getAcceptedIssuers().length);
        assertEquals("CN=localhost", manager.getAcceptedIssuers()[0].getSubjectX500Principal().getName());
    }

    @Test
    void verifiesTheHostNameInTheTlsLayer() throws Exception {
        // The certificate is trusted, but it was issued for other.example, not for localhost.
        SSLContext context = InternalTls.load(otherHostPem);
        try (SSLSocket socket = connect(context, "localhost", otherHostServer)) {
            assertThrows(SSLHandshakeException.class, socket::startHandshake);
        }
        try (SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket()) {
            assertEquals("HTTPS", socket.getSSLParameters().getEndpointIdentificationAlgorithm());
        }
        SSLEngine engine = context.createSSLEngine("localhost", 8443);
        assertEquals("HTTPS", engine.getSSLParameters().getEndpointIdentificationAlgorithm());
        assertEquals("HTTPS", context.getDefaultSSLParameters().getEndpointIdentificationAlgorithm());
    }

    @Test
    void refusesMissingOrInvalidCertificateFiles() throws IOException {
        assertThrows(IllegalStateException.class, () -> InternalTls.load(dir.resolve("missing.crt")));
        Path empty = Files.writeString(dir.resolve("empty.crt"), "not a certificate", StandardCharsets.US_ASCII);
        assertThrows(IllegalStateException.class, () -> InternalTls.load(empty));
        assertThrows(IllegalStateException.class, () -> InternalTls.load(dir));
    }

    @Test
    void readsThePathFromTheEnvironment() {
        assertEquals(Optional.empty(), InternalTls.fromEnvironment(Map.<String, String>of()::get));
        assertEquals(Optional.empty(), InternalTls.fromEnvironment(Map.of(InternalTls.CA_CERT_VARIABLE, " ")::get));
        Map<String, String> env = Map.of(InternalTls.CA_CERT_VARIABLE, internalPem.toString());
        SSLContext first = InternalTls.fromEnvironment(env::get).orElseThrow();
        assertTrue(first == InternalTls.fromEnvironment(env::get).orElseThrow(), "the context is built once and reused");
        assertThrows(IllegalStateException.class,
                () -> InternalTls.fromEnvironment(Map.of(InternalTls.CA_CERT_VARIABLE, dir.resolve("missing.crt").toString())::get));
    }

    private static SSLSocket connect(SSLContext context, String host, HttpsServer server) throws IOException {
        SSLSocket socket = (SSLSocket) context.getSocketFactory().createSocket(host, port(server));
        socket.setSoTimeout(5000);
        return socket;
    }

    private static int port(HttpsServer server) {
        return server.getAddress().getPort();
    }

    private static HttpsServer server(Path keyStore) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keyStore)) {
            store.load(in, PASSWORD.toCharArray());
        }
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, PASSWORD.toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        HttpsServer server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.createContext("/", exchange -> {
            byte[] body = "{\"status\":\"UP\",\"mongo\":\"UP\"}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        return server;
    }

    private static Path keyPair(String name, String dname, String san) throws Exception {
        Path store = dir.resolve(name + ".p12");
        keytool("-genkeypair", "-alias", name, "-keyalg", "EC", "-groupname", "secp256r1", "-validity", "2",
                "-dname", dname, "-ext", san, "-storetype", "PKCS12", "-keystore", store.toString(),
                "-storepass", PASSWORD, "-keypass", PASSWORD);
        return store;
    }

    private static Path exportPem(Path store, String alias) throws Exception {
        Path pem = dir.resolve(alias + ".crt");
        keytool("-exportcert", "-rfc", "-alias", alias, "-keystore", store.toString(), "-storepass", PASSWORD,
                "-file", pem.toString());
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
}
