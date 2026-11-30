package tn.supcom.museum.api.service;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLContextSpi;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocketFactory;
import javax.net.ssl.SSLSessionContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Trust for the API's internal HTTPS calls to CORE and IAM.
 *
 * <p>{@code INTERNAL_TLS_CA_CERT} names a PEM file with the certificate(s) to trust. In production it is
 * {@code /etc/smart-museum/tls/internal.crt}, written by {@code deployment/production/create-secrets.sh}.
 * Only these certificates are trusted for internal calls (not the public authorities of the JDK), and
 * the host name is always checked: the TLS layer itself performs HTTPS endpoint identification, in
 * addition to the host name verification of the HTTP client. Nothing here disables a check.
 *
 * <p>When the variable is not set (DEV over plain HTTP), the JAX-RS client keeps its default trust.
 *
 * <p>The context is built once per certificate path and reused: after renewing the certificate file,
 * restart WildFly so that the new certificate is loaded.
 */
public final class InternalTls {
    public static final String CA_CERT_VARIABLE = "INTERNAL_TLS_CA_CERT";

    private static final Object LOCK = new Object();
    private static volatile Cached cached;

    private record Cached(Path path, SSLContext context) { }

    private InternalTls() { }

    /** SSL context for internal calls, or empty when {@value #CA_CERT_VARIABLE} is not set. */
    public static Optional<SSLContext> fromEnvironment() {
        return fromEnvironment(System::getenv);
    }

    static Optional<SSLContext> fromEnvironment(Function<String, String> env) {
        Optional<Path> path = configuredPath(env);
        if (path.isEmpty()) return Optional.empty();
        Cached current = cached;
        if (current != null && current.path().equals(path.get())) return Optional.of(current.context());
        synchronized (LOCK) {
            current = cached;
            if (current == null || !current.path().equals(path.get())) {
                current = new Cached(path.get(), load(path.get()));
                cached = current;
            }
            return Optional.of(current.context());
        }
    }

    public static Optional<Path> configuredPath(Function<String, String> env) {
        String value = env.apply(CA_CERT_VARIABLE);
        return value == null || value.isBlank() ? Optional.empty() : Optional.of(Path.of(value.trim()));
    }

    /**
     * Builds a TLS client context that trusts exactly the certificates of {@code pemFile} and
     * enforces HTTPS host name identification on every socket and engine it creates.
     *
     * @throws IllegalStateException if the file is missing, unreadable or holds no X.509 certificate
     */
    public static SSLContext load(Path pemFile) {
        try {
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, new TrustManager[] {trustManager(pemFile)}, null);
            return new IdentifyingContext(context);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(CA_CERT_VARIABLE + ": the TLS context could not be created", e);
        }
    }

    /** Trust manager whose only trust anchors are the certificates of {@code pemFile}. */
    static X509TrustManager trustManager(Path pemFile) {
        List<X509Certificate> certificates = readCertificates(pemFile);
        try {
            KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            for (int i = 0; i < certificates.size(); i++) store.setCertificateEntry("internal-" + i, certificates.get(i));
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(store);
            for (TrustManager manager : factory.getTrustManagers()) {
                if (manager instanceof X509TrustManager x509) return x509;
            }
            throw new IllegalStateException(CA_CERT_VARIABLE + ": no X.509 trust manager is available");
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(CA_CERT_VARIABLE + ": the trust store could not be created", e);
        }
    }

    private static List<X509Certificate> readCertificates(Path pemFile) {
        if (!Files.isRegularFile(pemFile) || !Files.isReadable(pemFile)) {
            throw new IllegalStateException(CA_CERT_VARIABLE + " must name a readable certificate file: " + pemFile);
        }
        Collection<? extends Certificate> read;
        try (InputStream in = Files.newInputStream(pemFile)) {
            read = CertificateFactory.getInstance("X.509").generateCertificates(in);
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalStateException(CA_CERT_VARIABLE + " does not contain a valid X.509 certificate: " + pemFile, e);
        }
        List<X509Certificate> certificates = new ArrayList<>();
        for (Certificate certificate : read) {
            if (certificate instanceof X509Certificate x509) certificates.add(x509);
        }
        if (certificates.isEmpty()) {
            throw new IllegalStateException(CA_CERT_VARIABLE + " does not contain a valid X.509 certificate: " + pemFile);
        }
        return certificates;
    }

    private static <T extends SSLParameters> T identifying(T parameters) {
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        return parameters;
    }

    private static Socket identifying(Socket socket) {
        if (socket instanceof SSLSocket ssl) ssl.setSSLParameters(identifying(ssl.getSSLParameters()));
        return socket;
    }

    private static SSLEngine identifying(SSLEngine engine) {
        engine.setSSLParameters(identifying(engine.getSSLParameters()));
        return engine;
    }

    /** SSL context whose client sockets and engines always use HTTPS endpoint identification. */
    private static final class IdentifyingContext extends SSLContext {
        IdentifyingContext(SSLContext delegate) {
            super(new Spi(delegate), delegate.getProvider(), delegate.getProtocol());
        }
    }

    private static final class Spi extends SSLContextSpi {
        private final SSLContext delegate;

        Spi(SSLContext delegate) { this.delegate = delegate; }

        @Override
        protected void engineInit(KeyManager[] km, TrustManager[] tm, SecureRandom random) {
            throw new UnsupportedOperationException("The internal TLS context is already initialised");
        }

        @Override
        protected SSLSocketFactory engineGetSocketFactory() { return new IdentifyingSocketFactory(delegate.getSocketFactory()); }

        @Override
        protected SSLServerSocketFactory engineGetServerSocketFactory() { return delegate.getServerSocketFactory(); }

        @Override
        protected SSLEngine engineCreateSSLEngine() { return identifying(delegate.createSSLEngine()); }

        @Override
        protected SSLEngine engineCreateSSLEngine(String host, int port) { return identifying(delegate.createSSLEngine(host, port)); }

        @Override
        protected SSLSessionContext engineGetServerSessionContext() { return delegate.getServerSessionContext(); }

        @Override
        protected SSLSessionContext engineGetClientSessionContext() { return delegate.getClientSessionContext(); }

        @Override
        protected SSLParameters engineGetDefaultSSLParameters() { return identifying(delegate.getDefaultSSLParameters()); }

        @Override
        protected SSLParameters engineGetSupportedSSLParameters() { return delegate.getSupportedSSLParameters(); }
    }

    private static final class IdentifyingSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;

        IdentifyingSocketFactory(SSLSocketFactory delegate) { this.delegate = delegate; }

        @Override public String[] getDefaultCipherSuites() { return delegate.getDefaultCipherSuites(); }
        @Override public String[] getSupportedCipherSuites() { return delegate.getSupportedCipherSuites(); }
        @Override public Socket createSocket() throws IOException { return identifying(delegate.createSocket()); }
        @Override public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return identifying(delegate.createSocket(s, host, port, autoClose));
        }
        @Override public Socket createSocket(Socket s, InputStream consumed, boolean autoClose) throws IOException {
            return identifying(delegate.createSocket(s, consumed, autoClose));
        }
        @Override public Socket createSocket(String host, int port) throws IOException { return identifying(delegate.createSocket(host, port)); }
        @Override public Socket createSocket(String host, int port, InetAddress local, int localPort) throws IOException {
            return identifying(delegate.createSocket(host, port, local, localPort));
        }
        @Override public Socket createSocket(InetAddress host, int port) throws IOException { return identifying(delegate.createSocket(host, port)); }
        @Override public Socket createSocket(InetAddress address, int port, InetAddress local, int localPort) throws IOException {
            return identifying(delegate.createSocket(address, port, local, localPort));
        }
    }
}
