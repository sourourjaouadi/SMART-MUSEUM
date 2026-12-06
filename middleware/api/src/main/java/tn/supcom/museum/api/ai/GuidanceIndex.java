/*
 * Module  : GuidanceIndex
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.ai;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.googleai.GoogleAiEmbeddingModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.inmemory.InMemoryEmbeddingStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.logging.Logger;

/**
 * RAG des guides de conservation approuves ({@code guides/*.md}, redigés par l'equipe). Decoupage en
 * paragraphes au premier usage ; embeddings avec le fournisseur du modele (AI_EMBEDDING_MODEL) dans
 * un {@link InMemoryEmbeddingStore}. En mode mock, sans modele d'embedding ou en cas d'erreur :
 * score par mots-cles, pour que la recherche fonctionne toujours.
 */
@ApplicationScoped
public class GuidanceIndex {
    private static final Logger LOG = Logger.getLogger(GuidanceIndex.class.getName());
    static final List<String> GUIDES = List.of("guides/temperature-humidite.md", "guides/lumiere-uv.md",
            "guides/poussieres-vibrations.md");
    private static final Set<String> STOP_WORDS = Set.of("les", "des", "une", "est", "que", "qui", "pour", "dans",
            "avec", "sur", "par", "pas", "plus", "quel", "quelle", "quels", "quelles", "faut", "comment", "il",
            "elle", "son", "ses", "aux", "du", "de", "la", "le", "et", "ou", "en", "au", "ce", "cette", "mon",
            "notre", "nos", "the", "and", "salle", "zone", "doit", "peut", "avoir", "etre", "fait", "quoi");

    public record Chunk(String title, String reference, String text) { }
    public record Hit(String title, String reference, String text, double score) { }

    @Inject AiConfig config;
    private volatile List<Chunk> chunks;
    private volatile InMemoryEmbeddingStore<TextSegment> store;
    private volatile EmbeddingModel embeddingModel;
    private volatile boolean embeddingsTried;

    public GuidanceIndex() { }

    public GuidanceIndex(AiConfig config) {
        this.config = config;
    }

    /** "embeddings" ou "keywords". */
    public String method() {
        return store != null ? "embeddings" : "keywords";
    }

    public List<Hit> search(String query, int k) {
        List<Chunk> all = chunks();
        if (query == null || query.isBlank()) return List.of();
        initEmbeddings(all);
        if (store != null) {
            try {
                Embedding q = embeddingModel.embed(query).content();
                List<Hit> hits = new ArrayList<>();
                for (EmbeddingMatch<TextSegment> m : store.search(EmbeddingSearchRequest.builder()
                        .queryEmbedding(q).maxResults(k).minScore(0.3).build()).matches()) {
                    TextSegment s = m.embedded();
                    hits.add(new Hit(s.metadata().getString("title"), s.metadata().getString("reference"), s.text(), m.score()));
                }
                if (!hits.isEmpty()) return hits;
            } catch (RuntimeException e) {
                LOG.warning("Guidance embeddings failed (" + e.getClass().getSimpleName() + "); keyword search used.");
            }
        }
        return keywordSearch(all, query, k);
    }

    // ---- keyword fallback -----------------------------------------------------------------------

    static List<Hit> keywordSearch(List<Chunk> all, String query, int k) {
        Set<String> wanted = tokens(query);
        if (wanted.isEmpty()) return List.of();
        List<Hit> hits = new ArrayList<>();
        for (Chunk c : all) {
            Set<String> words = tokens(c.title() + " " + c.text());
            int matched = 0;
            for (String w : wanted) if (words.stream().anyMatch(x -> stem(x).equals(stem(w)))) matched++;
            if (matched == 0) continue;
            double titleBonus = tokens(c.title()).stream().anyMatch(t -> wanted.stream().anyMatch(w -> stem(t).equals(stem(w)))) ? 0.25 : 0;
            hits.add(new Hit(c.title(), c.reference(), c.text(), (double) matched / wanted.size() + titleBonus));
        }
        hits.sort(Comparator.comparingDouble(Hit::score).reversed());
        return hits.subList(0, Math.min(k, hits.size()));
    }

    static Set<String> tokens(String text) {
        String normalized = Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9]+", " ");
        Set<String> out = new HashSet<>();
        for (String t : normalized.split(" ")) if (t.length() >= 3 && !STOP_WORDS.contains(t)) out.add(t);
        return out;
    }

    /** Racine grossiere : humidite, humidity, humides -> humid. */
    private static String stem(String token) {
        return token.length() > 5 ? token.substring(0, 5) : token;
    }

    // ---- loading --------------------------------------------------------------------------------

    List<Chunk> chunks() {
        List<Chunk> c = chunks;
        if (c == null) {
            synchronized (this) {
                if (chunks == null) chunks = load();
                c = chunks;
            }
        }
        return c;
    }

    static List<Chunk> load() {
        List<Chunk> out = new ArrayList<>();
        for (String path : GUIDES) {
            try (InputStream in = GuidanceIndex.class.getClassLoader().getResourceAsStream(path)) {
                if (in == null) {
                    LOG.warning("Guide not found: " + path);
                    continue;
                }
                out.addAll(parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
            } catch (IOException e) {
                LOG.warning("Guide unreadable: " + path);
            }
        }
        return List.copyOf(out);
    }

    /** Titre "# ...", reference "Source : ...", puis un extrait par paragraphe (avec son intertitre). */
    static List<Chunk> parse(String markdown) {
        String title = "Guide de conservation", reference = "", heading = null;
        List<Chunk> out = new ArrayList<>();
        StringBuilder paragraph = new StringBuilder();
        try (BufferedReader reader = new BufferedReader(new java.io.StringReader(markdown + "\n\n"))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String l = line.strip();
                if (l.startsWith("# ")) { title = l.substring(2).strip(); continue; }
                if (l.startsWith("Source")) { reference = l; continue; }
                if (l.startsWith("## ")) { heading = l.substring(3).strip(); continue; }
                if (l.isEmpty()) {
                    if (!paragraph.isEmpty()) {
                        out.add(new Chunk(title, reference, (heading == null ? "" : heading + " : ") + paragraph.toString().strip()));
                        paragraph.setLength(0);
                    }
                    continue;
                }
                paragraph.append(l).append(' ');
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out;
    }

    private synchronized void initEmbeddings(List<Chunk> all) {
        if (embeddingsTried) return;
        embeddingsTried = true;
        if (config == null || config.mode().orElse(AiConfig.Mode.MOCK) == AiConfig.Mode.MOCK
                || config.embeddingModel() == null || config.effectiveBaseUrl() == null) return;
        try {
            EmbeddingModel model = switch (config.mode().get()) {
                case OLLAMA -> OllamaEmbeddingModel.builder().baseUrl(config.baseUrl()).modelName(config.embeddingModel())
                        .timeout(AiConfig.TIMEOUT).build();
                case OPENAI -> OpenAiEmbeddingModel.builder().baseUrl(config.baseUrl()).apiKey(config.apiKey())
                        .modelName(config.embeddingModel()).timeout(AiConfig.TIMEOUT).build();
                case GEMINI -> GoogleAiEmbeddingModel.builder().baseUrl(config.effectiveBaseUrl())
                        .apiKey(config.apiKey()).modelName(config.embeddingModel()).timeout(AiConfig.TIMEOUT).build();
                case MOCK -> null;
            };
            List<TextSegment> segments = new ArrayList<>();
            for (Chunk c : all) {
                segments.add(TextSegment.from(c.text(), Metadata.from("title", c.title()).put("reference", c.reference())));
            }
            List<Embedding> embeddings = model.embedAll(segments).content();
            InMemoryEmbeddingStore<TextSegment> s = new InMemoryEmbeddingStore<>();
            s.addAll(embeddings, segments);
            embeddingModel = model;
            store = s;
            LOG.info("Guidance index: " + segments.size() + " excerpts embedded with " + config.embeddingModel());
        } catch (RuntimeException e) {
            LOG.warning("Guidance embeddings unavailable (" + e.getClass().getSimpleName() + "); keyword search used.");
        }
    }

    /** Lecture d'un guide complet (tests et documentation). */
    static String read(String path) throws IOException {
        try (InputStream in = GuidanceIndex.class.getClassLoader().getResourceAsStream(path);
             BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return String.join("\n", r.lines().toList());
        }
    }
}
