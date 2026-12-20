/*
 * Module  : PromptRegistry
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Prompts systeme versionnes, lus dans {@code resources/prompts/*.md} au chargement de la classe.
 * <p>
 * Chaque fichier commence par un en-tete {@code ---} avec {@code id}, {@code version} et
 * {@code description}. Le texte du prompt est le corps du fichier, ses lignes non vides jointes par une
 * espace (les fichiers sont donc lisibles avec des lignes courtes). L'empreinte SHA-256 est calculee sur
 * ce texte exact : elle identifie le prompt envoye au modele dans chaque execution enregistree.
 * <p>
 * Une version publiee ne se modifie pas : tout changement donne un nouveau fichier et une nouvelle version,
 * pour que les anciens resultats restent reproductibles.
 */
public final class PromptRegistry {
    public static final String ASSISTANT = "assistant";
    public static final String EXPLAIN_ACTION = "explain-action";
    static final List<String> FILES = List.of("prompts/assistant.v1.md", "prompts/assistant.v2.md", "prompts/assistant.v3.md",
            "prompts/explain-action.v1.md");
    private static final Pattern ID = Pattern.compile("[a-z][a-z0-9-]{0,40}");
    private static final Pattern VERSION = Pattern.compile("v?([1-9][0-9]{0,3})");

    /** Prompt charge : identifiant, version, description, texte envoye au modele et son empreinte. */
    public record Prompt(String id, int version, String description, String text, String sha256) {
        public String reference() {
            return id + ".v" + version;
        }
    }

    private static final PromptRegistry DEFAULT = load(FILES);

    private final Map<String, List<Prompt>> prompts;

    private PromptRegistry(Map<String, List<Prompt>> prompts) {
        this.prompts = prompts;
    }

    /** Registre des prompts du WAR, charge une seule fois. */
    public static PromptRegistry instance() {
        return DEFAULT;
    }

    /** Toutes les versions, par identifiant puis version croissante. */
    public List<Prompt> all() {
        List<Prompt> out = new ArrayList<>();
        prompts.values().forEach(out::addAll);
        return out;
    }

    public Prompt latest(String id) {
        List<Prompt> versions = prompts.get(id);
        if (versions == null || versions.isEmpty()) throw new IllegalStateException("prompt inconnu : " + id);
        return versions.getLast();
    }

    public Optional<Prompt> version(String id, int version) {
        return prompts.getOrDefault(id, List.of()).stream().filter(p -> p.version() == version).findFirst();
    }

    /**
     * Version demandee ({@code "2"} ou {@code "v2"}), ou la plus recente si {@code requested} est vide.
     *
     * @throws IllegalArgumentException si la version demandee n'existe pas
     */
    public Prompt select(String id, String requested) {
        if (requested == null || requested.isBlank()) return latest(id);
        var m = VERSION.matcher(requested.strip().toLowerCase(Locale.ROOT));
        if (!m.matches()) throw new IllegalArgumentException("version de prompt invalide : " + requested);
        return version(id, Integer.parseInt(m.group(1)))
                .orElseThrow(() -> new IllegalArgumentException("version de prompt inexistante : " + id + ".v" + m.group(1)));
    }

    // ---- chargement ------------------------------------------------------------------------------

    static PromptRegistry load(List<String> files) {
        Map<String, List<Prompt>> byId = new LinkedHashMap<>();
        for (String file : files) {
            Prompt p = parse(file, read(file));
            List<Prompt> versions = byId.computeIfAbsent(p.id(), k -> new ArrayList<>());
            if (versions.stream().anyMatch(x -> x.version() == p.version()))
                throw new IllegalStateException("version de prompt en double : " + p.reference());
            versions.add(p);
        }
        byId.values().forEach(v -> v.sort(Comparator.comparingInt(Prompt::version)));
        return new PromptRegistry(byId);
    }

    private static String read(String file) {
        try (InputStream in = PromptRegistry.class.getClassLoader().getResourceAsStream(file)) {
            if (in == null) throw new IllegalStateException("prompt introuvable : " + file);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("prompt illisible : " + file, e);
        }
    }

    static Prompt parse(String file, String content) {
        String normalized = content.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) throw new IllegalStateException("en-tete manquant : " + file);
        int end = normalized.indexOf("\n---\n", 4);
        if (end < 0) throw new IllegalStateException("en-tete non ferme : " + file);
        Map<String, String> header = new LinkedHashMap<>();
        for (String line : normalized.substring(4, end).split("\n")) {
            int colon = line.indexOf(':');
            if (colon > 0) header.put(line.substring(0, colon).strip(), line.substring(colon + 1).strip());
        }
        String id = header.get("id");
        if (id == null || !ID.matcher(id).matches()) throw new IllegalStateException("id invalide : " + file);
        int version;
        try {
            version = Integer.parseInt(header.getOrDefault("version", ""));
        } catch (NumberFormatException e) {
            throw new IllegalStateException("version invalide : " + file);
        }
        if (version < 1) throw new IllegalStateException("version invalide : " + file);
        List<String> lines = new ArrayList<>();
        for (String line : normalized.substring(end + 5).split("\n")) {
            if (!line.isBlank()) lines.add(line.strip());
        }
        String text = String.join(" ", lines);
        if (text.isBlank()) throw new IllegalStateException("prompt vide : " + file);
        return new Prompt(id, version, header.getOrDefault("description", ""), text, sha256(text));
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 indisponible", e);
        }
    }
}
