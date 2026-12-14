/*
 * Module  : ControlScheduler
 * Auteur  : P2 (Middleware)
 * Date    : 2026-12-14
 * Version : 1.0
 */
package tn.supcom.museum.core.control;

import jakarta.annotation.PreDestroy;
import jakarta.annotation.Resource;
import jakarta.enterprise.concurrent.ManagedScheduledExecutorService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import tn.supcom.museum.core.climate.ClimateMonitor;

import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * Demarrage du controle HITL : branche le service sur les alertes de ClimateMonitor et lance la tache
 * periodique (expiration, delais, verification de l'effet) sur l'executeur planifie gere par WildFly
 * (Jakarta Concurrency, ressource par defaut du sous-systeme ee).
 */
@ApplicationScoped
public class ControlScheduler {
    private static final Logger LOG = Logger.getLogger(ControlScheduler.class.getName());
    static final long PERIOD_SECONDS = 30;

    @Inject ClimateMonitor monitor;
    @Inject ControlService control;

    @Resource
    ManagedScheduledExecutorService scheduler;

    private ScheduledFuture<?> task;

    void onStart(@Observes @Initialized(ApplicationScoped.class) Object init) {
        monitor.setListener(control);
        if (scheduler == null) {
            LOG.warning("Controle HITL : aucun executeur planifie, expiration et verification de l'effet inactives");
            return;
        }
        task = scheduler.scheduleWithFixedDelay(control::tick, PERIOD_SECONDS, PERIOD_SECONDS, TimeUnit.SECONDS);
        ControlConfig c = control.config();
        LOG.info("Controle HITL : enabled=" + c.enabled() + " simulatedOnly=" + c.simulatedOnly()
                + " ttl=" + c.proposalTtlMinutes() + "min twoApprovers=" + c.requireTwoApprovers()
                + " setpoint=[" + c.setpointMin() + "," + c.setpointMax() + "] effectWindow=" + c.effectWindowMinutes() + "min");
    }

    @PreDestroy
    void stop() {
        if (task != null) task.cancel(false);
    }
}
