package tn.supcom.museum.core.data;

import jakarta.data.repository.BasicRepository;
import jakarta.data.repository.Insert;
import jakarta.data.repository.Repository;
import tn.supcom.museum.core.entity.ZoneThresholdEntity;

import java.util.List;

/** Repository Jakarta Data des seuils de zone, implemente a l'execution par Eclipse JNoSQL (MongoDB). */
@Repository
public interface ZoneThresholdData extends BasicRepository<ZoneThresholdEntity, String> {

    @Insert
    ZoneThresholdEntity insert(ZoneThresholdEntity threshold);

    List<ZoneThresholdEntity> findByZoneId(String zoneId);
}
