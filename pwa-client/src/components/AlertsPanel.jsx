/*
 * Module  : AlertsPanel
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-14
 * Version : 1.0
 *
 * Read-only alert feed for the client dashboard (GET /api/alerts). Without zoneId the API returns the
 * alerts of every zone assigned to the signed-in user (403 for any other zone).
 * Acknowledging an alert is an ADMIN action and lives in the admin PWA, not here.
 */
import { useEffect, useState } from 'react';
import { getAlerts as defaultGetAlerts } from '../services/dataSource.js';

const PROPERTY_LABELS = { temperature: 'Température', humidity: 'Humidité relative' };
const STATE_LABELS = { OPEN: 'Ouverte', ACKNOWLEDGED: 'Prise en compte', RESOLVED: 'Résolue' };
const SEVERITY_LABELS = { CRITICAL: 'Critique', WARNING: 'Avertissement' };

function formatDate(value) {
  const date = new Date(value);
  return Number.isFinite(date.getTime()) ? date.toLocaleString() : '—';
}

function errorText(error) {
  if (error?.status === 401) return 'Votre session a expiré. Reconnectez-vous pour voir les alertes.';
  if (error?.status === 403) return 'Cette zone ne vous est pas attribuée.';
  return 'Les alertes n’ont pas pu être chargées. Réessayez plus tard.';
}

export default function AlertsPanel({ zoneId, mode, session = null, getAlerts = defaultGetAlerts }) {
  const [alerts, setAlerts] = useState([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);
  const needsSession = mode === 'api' && !session?.accessToken;

  useEffect(() => {
    let active = true;
    setAlerts([]);
    setError(null);
    if (needsSession) {
      setLoading(false);
      return () => { active = false; };
    }
    setLoading(true);
    getAlerts(zoneId, { mode })
      .then((items) => {
        if (active) setAlerts(items.filter((alert) => alert.state !== 'RESOLVED'));
      })
      .catch((caught) => {
        if (active) setError(errorText(caught));
      })
      .finally(() => {
        if (active) setLoading(false);
      });
    return () => { active = false; };
  }, [zoneId, mode, needsSession, getAlerts]);

  const openCount = alerts.filter((alert) => alert.state === 'OPEN').length;

  return (
    <section className="panel alerts-panel" id="alerts" aria-labelledby="alerts-title">
      <div className="panel__heading">
        <div>
          <p className="eyebrow">Surveillance</p>
          <h2 id="alerts-title">Alertes</h2>
        </div>
        <span className="alerts-panel__tag">
          {openCount > 0 ? `${openCount} ouverte${openCount > 1 ? 's' : ''}` : 'Aucune alerte ouverte'}
        </span>
      </div>

      {needsSession && <p className="alerts-panel__note">Connectez-vous pour voir les alertes de vos zones.</p>}
      {loading && <p role="status">Chargement des alertes…</p>}
      {error && <p className="alerts-panel__error" role="alert">{error}</p>}

      {!loading && !error && !needsSession && alerts.length === 0 && (
        <div className="alerts-panel__empty">
          <span className="alerts-panel__icon" aria-hidden="true">✓</span>
          <div>
            <strong>Aucune alerte en cours</strong>
            <p>{zoneId
              ? 'Les mesures de cette zone restent dans les seuils de conservation.'
              : 'Les mesures de vos zones restent dans les seuils de conservation.'}</p>
          </div>
        </div>
      )}

      {alerts.length > 0 && (
        <ul className="alerts-panel__list" aria-label="Alertes en cours">
          {alerts.map((alert) => (
            <li key={alert.alertId} className={`alerts-panel__item alerts-panel__item--${alert.severity.toLowerCase()}`}>
              <strong>
                {SEVERITY_LABELS[alert.severity] ?? alert.severity} · {PROPERTY_LABELS[alert.property] ?? alert.property}
                {!zoneId && <> · {alert.zoneId}</>}
              </strong>
              <span> — {STATE_LABELS[alert.state] ?? alert.state}</span>
              {alert.message && <p>{alert.message}</p>}
              <small>
                Depuis le {formatDate(alert.openedAt)}
                {Number.isFinite(alert.lastValue) && <> · dernière valeur {alert.lastValue} {alert.unit ?? ''}</>}
              </small>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}
