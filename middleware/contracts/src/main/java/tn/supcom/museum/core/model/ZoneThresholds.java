package tn.supcom.museum.core.model;

import java.util.ArrayList;
import java.util.List;

/** Seuils d'une zone : corps de GET et de PUT /zones/{zoneId}/thresholds. */
public class ZoneThresholds {
    public String zoneId;
    public List<ZoneThreshold> thresholds = new ArrayList<>();
    /** Renseigne par l'API (identifiant de l'ADMIN) ; ignore s'il vient du client. */
    public String updatedBy;

    public ZoneThresholds() {
    }

    public ZoneThresholds(String zoneId, List<ZoneThreshold> thresholds) {
        this.zoneId = zoneId;
        this.thresholds = thresholds;
    }
}
