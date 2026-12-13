package tn.supcom.museum.core.repository;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.core.data.ZoneThresholdData;
import tn.supcom.museum.core.entity.ZoneThresholdEntity;
import tn.supcom.museum.core.model.ZoneThreshold;

import java.time.Instant;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Optional;

/**
 * Acces aux seuils de zone via le repository Jakarta Data {@link ZoneThresholdData} (Eclipse JNoSQL).
 * Convertit les entites en objets du contrat REST ({@link ZoneThreshold}).
 */
@ApplicationScoped
public class ThresholdRepository {

    @Inject
    ZoneThresholdData data;

    public List<ZoneThreshold> findByZone(String zoneId) {
        return data.findByZoneId(zoneId).stream()
                .sorted(Comparator.comparing(e -> e.property))
                .map(ThresholdRepository::toModel).toList();
    }

    public Optional<ZoneThreshold> find(String zoneId, String property) {
        return data.findById(id(zoneId, property)).map(ThresholdRepository::toModel);
    }

    /** Cree ou remplace le seuil (PUT idempotent). */
    public ZoneThreshold save(ZoneThreshold threshold) {
        return toModel(data.save(toEntity(threshold)));
    }

    /** Insere le seuil s'il n'existe pas ; false s'il existe deja (les modifications ADMIN sont conservees). */
    public boolean insertIfAbsent(ZoneThreshold threshold) {
        String id = id(threshold.zoneId, threshold.property);
        if (data.findById(id).isPresent()) return false;
        try {
            data.insert(toEntity(threshold));
            return true;
        } catch (RuntimeException e) {
            if (data.findById(id).isPresent()) return false;
            throw e;
        }
    }

    static String id(String zoneId, String property) {
        return zoneId + ":" + property;
    }

    static ZoneThresholdEntity toEntity(ZoneThreshold t) {
        ZoneThresholdEntity e = new ZoneThresholdEntity();
        e.id = id(t.zoneId, t.property);
        e.zoneId = t.zoneId;
        e.property = t.property;
        e.min = t.min;
        e.max = t.max;
        e.target = t.target;
        e.hysteresis = t.hysteresis;
        e.maxRatePerHour = t.maxRatePerHour;
        e.consecutiveBreaches = t.consecutiveBreaches;
        e.updatedBy = t.updatedBy;
        e.updatedAt = t.updatedAt == null ? null : Date.from(Instant.parse(t.updatedAt));
        return e;
    }

    static ZoneThreshold toModel(ZoneThresholdEntity e) {
        ZoneThreshold t = new ZoneThreshold();
        t.zoneId = e.zoneId;
        t.property = e.property;
        t.min = e.min;
        t.max = e.max;
        t.target = e.target;
        t.hysteresis = e.hysteresis;
        t.maxRatePerHour = e.maxRatePerHour;
        t.consecutiveBreaches = e.consecutiveBreaches;
        t.updatedBy = e.updatedBy;
        t.updatedAt = e.updatedAt == null ? null : e.updatedAt.toInstant().toString();
        return t;
    }
}
