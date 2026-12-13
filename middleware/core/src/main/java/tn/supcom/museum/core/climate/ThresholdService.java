/*
 * Module  : ThresholdService
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-13
 * Version : 1.0
 */
package tn.supcom.museum.core.climate;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import tn.supcom.museum.core.error.ApiException;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.model.ZoneThresholds;
import tn.supcom.museum.core.repository.ThresholdRepository;
import tn.supcom.museum.core.repository.ZoneRepository;
import tn.supcom.museum.core.validation.SchemaHandler;

import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Lecture et modification (ADMIN, verifie par l'API) des seuils d'une zone. */
@ApplicationScoped
public class ThresholdService {

    @Inject
    ThresholdRepository thresholds;
    @Inject
    ZoneRepository zones;

    Clock clock = Clock.systemUTC();

    public ZoneThresholds get(String zoneId) {
        requireZone(zoneId);
        return new ZoneThresholds(zoneId, thresholds.findByZone(zoneId));
    }

    /**
     * Cree ou remplace les seuils donnes (temperature et/ou humidity). Tout est valide avant la premiere
     * ecriture : une requete invalide ne modifie rien.
     */
    public ZoneThresholds put(String zoneId, ZoneThresholds body) {
        requireZone(zoneId);
        if (body == null || body.thresholds == null || body.thresholds.isEmpty())
            throw ApiException.invalidThreshold("thresholds doit contenir au moins un seuil");
        if (body.updatedBy == null || body.updatedBy.isBlank())
            throw ApiException.invalidThreshold("updatedBy obligatoire");
        Set<String> seen = new HashSet<>();
        for (ZoneThreshold t : body.thresholds) {
            Thresholds.validate(t);
            if (t.zoneId != null && !t.zoneId.equals(zoneId))
                throw ApiException.invalidThreshold("zoneId du seuil different de celui de l'URL");
            if (!seen.add(t.property)) throw ApiException.invalidThreshold("propriete en double : " + t.property);
        }
        String now = clock.instant().toString();
        for (ZoneThreshold t : body.thresholds) {
            t.zoneId = zoneId;
            t.updatedBy = body.updatedBy;
            t.updatedAt = now;
            thresholds.save(t);
        }
        return get(zoneId);
    }

    /** Valeurs d'exemple du DEV, inserees seulement si absentes (les modifications ADMIN sont conservees). */
    public void seedDevDefaults(List<String> zoneIds) {
        for (String zoneId : zoneIds)
            for (ZoneThreshold t : Thresholds.devDefaults(zoneId)) {
                t.updatedBy = "seed";
                t.updatedAt = clock.instant().toString();
                thresholds.insertIfAbsent(t);
            }
    }

    private void requireZone(String zoneId) {
        if (zoneId == null || !SchemaHandler.ID.matcher(zoneId).matches())
            throw ApiException.badRequest("Identifiant invalide : zoneId");
        if (zones.findById(zoneId).isEmpty()) throw ApiException.notFound("Zone inconnue : " + zoneId);
    }
}
