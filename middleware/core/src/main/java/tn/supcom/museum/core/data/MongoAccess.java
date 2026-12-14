/*
 * Module  : MongoAccess
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.data;

import com.mongodb.AuthenticationMechanism;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import tn.supcom.museum.core.error.ApiException;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Acces direct a MongoDB (pilote deja embarque par jnosql-mongodb) pour les operations atomiques que
 * Jakarta Data ne couvre pas : mises a jour conditionnelles (findOneAndUpdate) et index uniques partiels.
 * Utilise les memes variables JNOSQL_* que JNoSQL et les memes garde-fous DEV/PROD que
 * {@link tn.supcom.museum.core.config.RuntimeConfiguration}.
 */
@ApplicationScoped
public class MongoAccess {
    private static final Logger LOG = Logger.getLogger(MongoAccess.class.getName());
    private static final int TIMEOUT_SECONDS = 5;

    private volatile MongoClient client;
    private volatile MongoDatabase database;

    /** Base de donnees configuree ; 503 SERVICE_UNAVAILABLE si la configuration ou la connexion echoue. */
    public MongoDatabase database() {
        MongoDatabase current = database;
        if (current != null) return current;
        synchronized (this) {
            if (database == null) open(System.getenv());
            return database;
        }
    }

    @PreDestroy
    void close() {
        MongoClient existing = client;
        if (existing != null) existing.close();
    }

    private void open(Map<String, String> env) {
        String profile = required(env, "SMART_MUSEUM_ENV").toLowerCase(Locale.ROOT);
        String host = required(env, "JNOSQL_MONGODB_HOST");
        String name = required(env, "JNOSQL_DOCUMENT_DATABASE");
        if (profile.equals("dev") && (!(host.equalsIgnoreCase("localhost:27018") || host.equals("127.0.0.1:27018"))
                || !name.equals("museum_m2_sandbox")))
            throw ApiException.unavailable("DEV doit utiliser le bac a sable MongoDB isole");
        if (profile.equals("prod") && (host.toLowerCase(Locale.ROOT).contains(":27018")
                || name.equalsIgnoreCase("museum_m2_sandbox") || name.equalsIgnoreCase("museum")))
            throw ApiException.unavailable("PROD ne doit pas utiliser le bac a sable MongoDB");
        try {
            MongoClientSettings.Builder settings = MongoClientSettings.builder()
                    .applyConnectionString(new ConnectionString("mongodb://" + host))
                    .applyToClusterSettings(b -> b.serverSelectionTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    .applyToSocketSettings(b -> b.connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            MongoCredential credential = credential(env);
            if (credential != null) settings.credential(credential);
            MongoClient created = MongoClients.create(settings.build());
            client = created;
            database = created.getDatabase(name);
        } catch (RuntimeException e) {
            LOG.warning("Connexion MongoDB directe impossible : " + e.getClass().getSimpleName());
            throw ApiException.unavailable("Stockage indisponible");
        }
    }

    private static MongoCredential credential(Map<String, String> env) {
        String user = env.get("JNOSQL_MONGODB_USER");
        if (user == null || user.isBlank()) return null;
        String password = required(env, "JNOSQL_MONGODB_PASSWORD");
        String source = required(env, "JNOSQL_MONGODB_AUTHENTICATION_SOURCE");
        MongoCredential credential = MongoCredential.createCredential(user, source, password.toCharArray());
        String mechanism = env.get("JNOSQL_MONGODB_AUTHENTICATION_MECHANISM");
        if (mechanism != null && !mechanism.isBlank())
            credential = credential.withMechanism(AuthenticationMechanism.fromMechanismName(mechanism.trim()));
        return credential;
    }

    private static String required(Map<String, String> env, String name) {
        String value = env.get(name);
        if (value == null || value.isBlank()) throw ApiException.unavailable("Configuration MongoDB incomplete");
        return value.trim();
    }
}
