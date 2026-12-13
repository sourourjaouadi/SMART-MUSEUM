package tn.supcom.museum.core.entity;

import jakarta.nosql.Column;
import jakarta.nosql.Entity;
import jakarta.nosql.Id;

import java.util.Date;

/**
 * Seuil de conservation (collection "zone_thresholds"), mappe par Jakarta NoSQL.
 * L'identifiant est "zoneId:property" : un seul document par zone et par propriete.
 */
@Entity("zone_thresholds")
public class ZoneThresholdEntity {

    @Id
    public String id;

    @Column
    public String zoneId;

    @Column
    public String property;

    @Column
    public Double min;

    @Column
    public Double max;

    @Column
    public Double target;

    @Column
    public Double hysteresis;

    @Column
    public Double maxRatePerHour;

    @Column
    public Integer consecutiveBreaches;

    @Column
    public String updatedBy;

    @Column
    public Date updatedAt;

    public ZoneThresholdEntity() {
    }
}
