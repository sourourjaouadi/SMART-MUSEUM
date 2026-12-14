/*
 * Module  : RepositoryControlEnvironment
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.json.bind.Jsonb;
import jakarta.json.bind.JsonbBuilder;
import tn.supcom.museum.core.climate.AlertStore;
import tn.supcom.museum.core.model.Alert;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.ZoneThreshold;
import tn.supcom.museum.core.repository.DeviceRepository;
import tn.supcom.museum.core.repository.MeasurementRepository;
import tn.supcom.museum.core.repository.ThingRepository;
import tn.supcom.museum.core.repository.ThresholdRepository;
import tn.supcom.museum.core.wot.ActionSpec;
import tn.supcom.museum.core.wot.ThingDescriptionValidator;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Implementation par les depots JNoSQL et le magasin d'alertes existants. */
@ApplicationScoped
public class RepositoryControlEnvironment implements ControlEnvironment {
    private static final Jsonb JSON = JsonbBuilder.create();

    @Inject ThresholdRepository thresholds;
    @Inject DeviceRepository devices;
    @Inject ThingRepository things;
    @Inject MeasurementRepository measurements;
    @Inject AlertStore alerts;

    @Override
    public Optional<ZoneThreshold> threshold(String zoneId, String property) {
        return thresholds.find(zoneId, property);
    }

    @Override
    public List<Device> devicesInZone(String zoneId) {
        return devices.findIdsByZone(zoneId).stream().map(devices::findById).flatMap(Optional::stream).toList();
    }

    @Override
    public Optional<Device> device(String deviceId) {
        return devices.findById(deviceId);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, ActionSpec> actions(String deviceId) {
        return things.findJson(deviceId)
                .map(json -> ThingDescriptionValidator.declaredActions((Map<String, Object>) JSON.fromJson(json, Map.class)))
                .orElse(Map.of());
    }

    @Override
    public Optional<Measurement> latest(String zoneId, String property, Instant from, Instant to) {
        return measurements.findRecentInZone(zoneId, property, from, to, 1).stream().findFirst();
    }

    @Override
    public Optional<Alert> alert(String alertId) {
        return alerts.find(alertId);
    }

    @Override
    public Optional<Alert> activeOutOfRange(String zoneId, String property) {
        return alerts.findActive(zoneId, property, Alert.OUT_OF_RANGE);
    }

    @Override
    public void setActionNote(String alertId, String note) {
        alerts.setActionNote(alertId, note);
    }
}
