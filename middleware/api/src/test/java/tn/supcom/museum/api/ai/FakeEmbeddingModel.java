/*
 * Module  : FakeEmbeddingModel
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-06
 * Version : 1.0
 *
 * Deterministic embedding model for RAG tests. It maps conservation vocabulary to a tiny
 * three-dimensional space so semantic-retrieval tests never depend on a provider or the network.
 */
package tn.supcom.museum.api.ai;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

final class FakeEmbeddingModel implements EmbeddingModel {
    static final String MODEL_NAME = "fake-embedding";
    final AtomicInteger embedAllCalls = new AtomicInteger();
    final AtomicInteger queryCalls = new AtomicInteger();
    final List<TextSegment> embeddedSegments = new ArrayList<>();

    @Override
    public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
        embedAllCalls.incrementAndGet();
        synchronized (embeddedSegments) {
            embeddedSegments.addAll(segments);
        }
        return Response.from(segments.stream()
                .map(segment -> Embedding.from(documentVector(segment.text())))
                .toList());
    }

    @Override
    public Response<Embedding> embed(String text) {
        queryCalls.incrementAndGet();
        return Response.from(Embedding.from(queryVector(text)));
    }

    @Override
    public String modelName() {
        return MODEL_NAME;
    }

    @Override
    public int dimension() {
        return 3;
    }

    private static float[] documentVector(String text) {
        float[] counts = counts(text);
        if (isUnmatched(counts)) {
            // A chunk without a recognised topic must not become a perfect match for an unrelated
            // query. Keep it weakly positive; unmatched queries use a negative vector.
            return new float[]{0.001f, 0.001f, 0.001f};
        }
        return new float[]{counts[0] + 0.01f, counts[1] + 0.01f, counts[2] + 0.01f};
    }

    private static float[] queryVector(String text) {
        float[] counts = counts(text);
        return isUnmatched(counts) ? new float[]{-1f, -1f, -1f} : counts;
    }

    private static float[] counts(String text) {
        String normalized = normalize(text);
        float humidity = count(normalized, "humidite", "climat", "temperature", "chaleur", "moisissure",
                "fissure", "bois", "condensation", "humidity", "moisture", "wooden", "crack", "fungus");
        float light = count(normalized, "lumiere", "ultraviolet", "uv", "lux", "eclairement", "exposition",
                "light", "textile", "pigment", "teinture");
        float dust = count(normalized, "poussiere", "vibration", "polluant", "chantier", "dust", "shock");
        return new float[]{humidity, light, dust};
    }

    private static boolean isUnmatched(float[] counts) {
        return counts[0] == 0 && counts[1] == 0 && counts[2] == 0;
    }

    private static int count(String text, String... terms) {
        int count = 0;
        for (String term : terms) if (text.contains(term)) count++;
        return count;
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
    }
}
