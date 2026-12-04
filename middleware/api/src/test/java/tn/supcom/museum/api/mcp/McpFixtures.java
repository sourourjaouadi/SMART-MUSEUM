/*
 * Module  : McpFixtures
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-04
 * Version : 1.0
 */
package tn.supcom.museum.api.mcp;

import tn.supcom.museum.api.ai.AiConfig;
import tn.supcom.museum.api.ai.GuidanceIndex;
import tn.supcom.museum.api.error.ApiException;
import tn.supcom.museum.api.service.ApiAuthorizationService;
import tn.supcom.museum.api.service.InternalServiceClient;
import tn.supcom.museum.core.model.Device;
import tn.supcom.museum.core.model.Location;
import tn.supcom.museum.core.model.Measurement;
import tn.supcom.museum.core.model.Zone;
import tn.supcom.museum.iam.model.AuthenticatedUser;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Doubles de test (aucun reseau) : deux salles, deux capteurs, une mesure recente et une ancienne. */
public final class McpFixtures {
    public static final Instant NOW = Instant.parse("2026-12-04T10:00:00Z");
    public static final AuthenticatedUser CLIENT_SALLE_01 = new AuthenticatedUser("client-1", "CLIENT", List.of("salle-01"));
    public static final AuthenticatedUser ADMIN = new AuthenticatedUser("admin-1", "ADMIN", List.of());

    private McpFixtures() { }

    public static InternalServiceClient services() {
        return new InternalServiceClient() {
            @Override public List<Zone> zones() {
                return List.of(new Zone("salle-01", "Galerie textile", new Location(36.8, 10.18, 0)),
                        new Zone("salle-02", "Salle des manuscrits", new Location(36.8, 10.19, 1)));
            }
            @Override public List<Measurement> latest(String zone) {
                if ("salle-01".equals(zone)) return List.of(m("bme280-01", "salle-01", "temperature", 21.4, "°C", "2026-12-04T09:58:00Z"),
                        m("bme280-01", "salle-01", "humidity", 48.0, "%", "2026-12-04T09:58:00Z"));
                if ("salle-02".equals(zone)) return List.of(m("sim-bme280-02", "salle-02", "humidity", 71.0, "%", "2026-12-04T08:00:00Z"));
                return List.of();
            }
            @Override public Device device(String id) {
                if ("bme280-01".equals(id)) return d("bme280-01", "salle-01", "2026-12-04T09:59:00Z");
                if ("sim-bme280-02".equals(id)) return d("sim-bme280-02", "salle-02", "2026-12-04T07:00:00Z");
                throw ApiException.notFound("device " + id);
            }
            @Override public List<Device> devices(String status) {
                return List.of(device("bme280-01"), device("sim-bme280-02"));
            }
            @Override public List<Measurement> history(String device, String property, String from, String to, int limit) {
                List<Measurement> out = new ArrayList<>();
                double[] values = {20.0, 22.0, 21.0};
                for (int i = 0; i < values.length; i++)
                    out.add(m(device, "salle-01", property, values[i], "°C", "2026-12-04T0" + (7 + i) + ":00:00Z"));
                return out;
            }
        };
    }

    public static McpService mcpService() {
        McpService service = new McpService();
        service.services = services();
        service.authorization = new ApiAuthorizationService();
        service.guidance = new GuidanceIndex(AiConfig.of(Map.of()));
        service.clock = Clock.fixed(NOW, ZoneOffset.UTC);
        return service;
    }

    private static Measurement m(String device, String zone, String property, double value, String unit, String at) {
        Measurement m = new Measurement();
        m.deviceId = device;
        m.zoneId = zone;
        m.property = property;
        m.value = value;
        m.unit = unit;
        m.observedAt = at;
        m.source = device.startsWith("sim-") ? "simulated" : "real";
        m.quality = "good";
        return m;
    }

    private static Device d(String id, String zone, String lastSeen) {
        Device d = new Device();
        d.deviceId = id;
        d.zoneId = zone;
        d.status = Device.ACTIVE;
        d.type = "BME280";
        d.lastSeenAt = lastSeen;
        return d;
    }
}
