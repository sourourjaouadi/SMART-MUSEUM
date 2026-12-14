/*
 * Module  : ClimateMonitor
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.climate;

import jakarta.annotation.Resource;
import jakarta.enterprise.concurrent.ManagedExecutorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.core.config.Env;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.repository.MeasurementRepository;
import tn.supcom.museum.core.repository.ThresholdRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Surveillance du climat, appelee apres chaque mesure ACCEPTEE (jamais pour un doublon ou un rejet).
 * Une panne de la surveillance ne fait jamais echouer ni ralentir l'ingestion : l'evaluation est faite
 * sur l'executeur gere de WildFly, toute erreur est interceptee et journalisee de facon bornee.
 */
@ApplicationScoped
public class ClimateMonitor {
    private static final Logger LOG = Logger.getLogger(ClimateMonitor.class.getName());
    private static final long LOG_INTERVAL_MILLIS = 60_000;
    private static final int WINDOW_LIMIT = 1000;

    /** Abonnes aux ouvertures et resolutions d'alertes (moteur de politique, phase HITL). */
    public interface AlertListener {
        default void opened(Alert alert, ZoneThreshold threshold) {
        }

        default void refreshed(Alert alert, ZoneThreshold threshold) {
        }

        default void resolved(Alert alert) {
        }
    }

    /** Fenetre de mesures : (zoneId, property, from, to) -&gt; mesures, la plus recente d'abord. */
    @FunctionalInterface
    public interface Window {
        List<Measurement> recent(String zoneId, String property, Instant from, Instant to);
    }

    @Inject
    ThresholdRepository thresholds;
    @Inject
    MeasurementRepository measurements;
    @Inject
    AlertStore alerts;
    @Resource
    ManagedExecutorService executor;

    Clock clock = Clock.systemUTC();
    double criticalFactor = criticalFactorFromEnvironment();
    AlertListener listener = new AlertListener() { };
    Window window;
    java.util.function.BiFunction<String, String, Optional<ZoneThreshold>> thresholdLookup;
    private final AtomicLong lastFailureLog = new AtomicLong();

    /** Point d'entree de l'ingestion : n'echoue jamais et ne bloque pas. */
    public void onAccepted(Measurement m) {
        if (m == null || m.property == null || !Thresholds.PROPERTIES.contains(m.property)) return;
        Runnable task = () -> evaluateSafely(m);
        ManagedExecutorService pool = executor;
        if (pool == null) {
            task.run();
            return;
        }
        try {
            pool.execute(task);
        } catch (RejectedExecutionException e) {
            logFailure(e);
        }
    }

    /** Remplace l'abonne aux alertes (appele par le moteur de politique au demarrage). */
    public void setListener(AlertListener listener) {
        this.listener = listener == null ? new AlertListener() { } : listener;
    }

    void evaluateSafely(Measurement m) {
        try {
            evaluate(m);
        } catch (RuntimeException e) {
            logFailure(e);
        }
    }

    /** Evaluation synchrone (tests et executeur). */
    void evaluate(Measurement m) {
        Instant now = clock.instant();
        Instant observed = Instant.parse(m.observedAt);
        if (observed.isBefore(now.minus(ClimateRules.FRESHNESS))) return; // donnees anciennes : pas du temps reel
        Optional<ZoneThreshold> found = lookup().apply(m.zoneId, m.property);
        if (found.isEmpty()) return;
        ZoneThreshold threshold = found.get();

        List<ClimateRules.Point> hour = window().recent(m.zoneId, m.property, now.minus(ClimateRules.RATE_WINDOW),
                        now.plus(Duration.ofMinutes(5))).stream()
                .filter(x -> x.value != null)
                .map(x -> new ClimateRules.Point(x.value, Instant.parse(x.observedAt), x.deviceId))
                .toList();
        Instant freshFrom = now.minus(ClimateRules.FRESHNESS);
        List<ClimateRules.Point> fresh = hour.stream().filter(p -> !p.observedAt().isBefore(freshFrom)).toList();

        apply(m, threshold, Alert.OUT_OF_RANGE, ClimateRules.range(threshold, fresh, criticalFactor), now);
        apply(m, threshold, Alert.RATE_OF_CHANGE, ClimateRules.rate(threshold, hour), now);
    }

    private void apply(Measurement m, ZoneThreshold threshold, String rule, ClimateRules.Result result, Instant now) {
        switch (result.status()) {
            case BREACH -> {
                Alert candidate = new Alert();
                candidate.zoneId = m.zoneId;
                candidate.property = m.property;
                candidate.rule = rule;
                candidate.severity = result.severity();
                candidate.message = result.message();
                candidate.openedAt = now.toString();
                candidate.lastValue = m.value;
                candidate.unit = Thresholds.unit(m.property);
                candidate.lastDeviceId = m.deviceId;
                candidate.lastObservedAt = m.observedAt;
                AlertStore.Opened opened = alerts.openOrRefresh(candidate);
                if (opened.created()) {
                    LOG.info(() -> "Alerte ouverte zone=" + m.zoneId + " property=" + m.property + " rule=" + rule
                            + " severity=" + opened.alert().severity);
                    listener.opened(opened.alert(), threshold);
                } else {
                    listener.refreshed(opened.alert(), threshold);
                }
            }
            case RECOVERED -> alerts.resolveActive(m.zoneId, m.property, rule, now).ifPresent(resolved -> {
                LOG.info(() -> "Alerte resolue zone=" + m.zoneId + " property=" + m.property + " rule=" + rule);
                listener.resolved(resolved);
            });
            default -> { }
        }
    }

    private Window window() {
        if (window != null) return window;
        return (zone, property, from, to) -> measurements.findRecentInZone(zone, property, from, to, WINDOW_LIMIT);
    }

    private java.util.function.BiFunction<String, String, Optional<ZoneThreshold>> lookup() {
        if (thresholdLookup != null) return thresholdLookup;
        return thresholds::find;
    }

    /** Journalisation bornee : une ligne par minute au plus, classe de l'exception seulement. */
    private void logFailure(Exception e) {
        long now = System.currentTimeMillis(), last = lastFailureLog.get();
        if (now - last >= LOG_INTERVAL_MILLIS && lastFailureLog.compareAndSet(last, now))
            LOG.warning("Surveillance du climat impossible (" + e.getClass().getSimpleName()
                    + ") ; l'ingestion n'est pas affectee");
    }

    static double criticalFactorFromEnvironment() {
        return parseCriticalFactor(Env.get("CLIMATE_CRITICAL_FACTOR", null));
    }

    /** CLIMATE_CRITICAL_FACTOR : nombre entre 1 et 10, 2 par defaut. */
    public static double parseCriticalFactor(String value) {
        if (value == null || value.isBlank()) return ClimateRules.DEFAULT_CRITICAL_FACTOR;
        double v;
        try {
            v = Double.parseDouble(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("CLIMATE_CRITICAL_FACTOR must be a number between 1 and 10");
        }
        if (!(v >= 1 && v <= 10)) throw new IllegalStateException("CLIMATE_CRITICAL_FACTOR must be a number between 1 and 10");
        return v;
    }
}
