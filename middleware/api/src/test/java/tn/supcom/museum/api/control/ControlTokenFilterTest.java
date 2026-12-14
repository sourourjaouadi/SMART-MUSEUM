package tn.supcom.museum.api.control;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Jeton du pont : mauvais jeton, jeton d'ingestion ou inter-services, ou jeton non configure -> 401. */
class ControlTokenFilterTest {
    private static final String CONTROL = "control-token-for-tests-0123456789";
    private static final String INGEST = "ingest-token-for-tests-0123456789ab";
    private static final String INTER = "inter-token-for-tests-0123456789abc";

    private static Map<String, String> env() {
        Map<String, String> env = new HashMap<>();
        env.put("CONTROL_SERVICE_TOKEN", CONTROL);
        env.put("INGEST_SERVICE_TOKEN", INGEST);
        env.put("INTER_SERVICE_TOKEN", INTER);
        return env;
    }

    @Test
    void onlyTheExactControlTokenIsAccepted() {
        Map<String, String> env = env();
        assertTrue(ControlTokenFilter.valid(env::get, CONTROL));
        assertFalse(ControlTokenFilter.valid(env::get, null));
        assertFalse(ControlTokenFilter.valid(env::get, ""));
        assertFalse(ControlTokenFilter.valid(env::get, CONTROL + "x"));
        assertFalse(ControlTokenFilter.valid(env::get, CONTROL.substring(1)));
        assertFalse(ControlTokenFilter.valid(env::get, INGEST), "le jeton d'ingestion ne pilote jamais rien");
        assertFalse(ControlTokenFilter.valid(env::get, INTER));
    }

    @Test
    void missingWeakOrReusedConfigurationDisablesTheBridge() {
        Map<String, String> env = env();
        env.remove("CONTROL_SERVICE_TOKEN");
        assertFalse(ControlTokenFilter.valid(env::get, CONTROL));
        env.put("CONTROL_SERVICE_TOKEN", "short");
        assertFalse(ControlTokenFilter.valid(env::get, "short"));
        env.put("CONTROL_SERVICE_TOKEN", INGEST);
        assertFalse(ControlTokenFilter.valid(env::get, INGEST), "configuration reutilisant le jeton d'ingestion : refusee");
    }
}
