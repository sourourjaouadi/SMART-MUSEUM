import { useCallback, useEffect, useState } from 'react';
import { PROPERTY_LABELS, formatDateTime } from './climateFormat.js';

const STATES = ['OPEN', 'ACKNOWLEDGED', 'RESOLVED'];
const SEVERITY_ORDER = { CRITICAL: 0, WARNING: 1 };

/** Conservation alerts by zone and severity; an ADMIN acknowledges an OPEN alert (it stays open until resolved). */
export default function AlertsPage({ climate, zones, isDemo }) {
  const [zoneFilter, setZoneFilter] = useState('all');
  const [stateFilter, setStateFilter] = useState('OPEN');
  const [severityFilter, setSeverityFilter] = useState('all');
  const [alerts, setAlerts] = useState([]);
  const [status, setStatus] = useState('loading');
  const [error, setError] = useState('');
  const [busyId, setBusyId] = useState(null);
  const [actionError, setActionError] = useState('');
  const [notice, setNotice] = useState('');

  const load = useCallback(async () => {
    setStatus('loading');
    setError('');
    try {
      const items = await climate.getAlerts({
        zoneId: zoneFilter === 'all' ? undefined : zoneFilter,
        state: stateFilter === 'all' ? undefined : stateFilter,
      });
      setAlerts(items);
      setStatus('ready');
    } catch (err) {
      setError(err?.message || 'Alerts could not be loaded.');
      setStatus('error');
    }
  }, [climate, zoneFilter, stateFilter]);

  useEffect(() => { void load(); }, [load]);

  async function acknowledge(alertId) {
    if (busyId) return;
    setBusyId(alertId);
    setActionError('');
    setNotice('');
    try {
      const saved = await climate.acknowledgeAlert(alertId);
      setAlerts((items) => items.map((item) => (item.alertId === alertId ? saved : item))
        .filter((item) => stateFilter === 'all' || item.state === stateFilter));
      setNotice(isDemo
        ? `${alertId} acknowledged in the demo. Nothing was sent to a server.`
        : `${alertId} acknowledged on the server. It stays visible until the measurements return within the thresholds.`);
    } catch (err) {
      setActionError(err?.message || 'The alert could not be acknowledged.');
      if (err?.status === 404 || err?.status === 409) void load();
    } finally {
      setBusyId(null);
    }
  }

  const rows = alerts
    .filter((alert) => severityFilter === 'all' || alert.severity === severityFilter)
    .sort((a, b) => (SEVERITY_ORDER[a.severity] ?? 2) - (SEVERITY_ORDER[b.severity] ?? 2)
      || String(b.openedAt ?? '').localeCompare(String(a.openedAt ?? '')));

  return <section className="admin-panel" aria-labelledby="alerts-title">
    <div className="admin-panel__heading">
      <div><p className="admin-eyebrow">Conservation monitoring</p><h2 id="alerts-title">Climate alerts</h2></div>
      <button type="button" className="admin-button admin-button--quiet" onClick={() => void load()} disabled={status === 'loading'}>Refresh</button>
    </div>
    <div className="admin-toolbar">
      <label className="admin-filter"><span className="sr-only">Alert zone</span><select aria-label="Alert zone" value={zoneFilter} onChange={(e) => setZoneFilter(e.target.value)}><option value="all">All zones</option>{zones.map((z) => <option key={z.zoneId} value={z.zoneId}>{z.zoneId}</option>)}</select></label>
      <label className="admin-filter"><span className="sr-only">Alert state</span><select aria-label="Alert state" value={stateFilter} onChange={(e) => setStateFilter(e.target.value)}><option value="all">All states</option>{STATES.map((s) => <option key={s} value={s}>{s}</option>)}</select></label>
      <label className="admin-filter"><span className="sr-only">Alert severity</span><select aria-label="Alert severity" value={severityFilter} onChange={(e) => setSeverityFilter(e.target.value)}><option value="all">All severities</option><option value="CRITICAL">CRITICAL</option><option value="WARNING">WARNING</option></select></label>
    </div>
    {notice && <p className="admin-notice" role="status">{notice}</p>}
    {status === 'loading' && <div className="admin-state" role="status">Loading alerts…</div>}
    {status === 'error' && <div className="admin-state admin-state--error" role="alert"><span>{error}</span><button type="button" onClick={() => void load()}>Retry</button></div>}
    {status === 'ready' && (rows.length === 0
      ? <div className="admin-empty"><strong>No alerts match these filters</strong><span>Alerts open automatically when accepted measurements leave the zone thresholds.</span></div>
      : <div className="admin-table-wrap"><table className="admin-table">
        <caption className="sr-only">Climate alerts</caption>
        <thead><tr><th scope="col">Severity</th><th scope="col">Zone</th><th scope="col">Measurement</th><th scope="col">Rule</th><th scope="col">Last value</th><th scope="col">Open since</th><th scope="col">State</th><th scope="col">Action</th></tr></thead>
        <tbody>{rows.map((alert) => <tr key={alert.alertId}>
          <td><span className={`admin-status admin-status--${alert.severity === 'CRITICAL' ? 'rejected' : 'pending'}`}>{alert.severity}</span></td>
          <td>{alert.zoneId}</td>
          <td>{PROPERTY_LABELS[alert.property] ?? alert.property}{alert.message && <small className="admin-cell-note">{alert.message}</small>}</td>
          <td>{alert.rule ?? '—'}</td>
          <td>{Number.isFinite(alert.lastValue) ? `${alert.lastValue} ${alert.unit ?? ''}` : '—'}</td>
          <td>{formatDateTime(alert.openedAt)}</td>
          <td>{alert.state}{alert.acknowledgedBy && <small className="admin-cell-note">by {alert.acknowledgedBy}</small>}</td>
          <td>{alert.state === 'OPEN'
            ? <button type="button" className="admin-button admin-button--quiet" disabled={Boolean(busyId)} onClick={() => void acknowledge(alert.alertId)}>{busyId === alert.alertId ? 'Saving…' : 'Acknowledge'}</button>
            : '—'}</td>
        </tr>)}</tbody>
      </table></div>)}
    {actionError && <p className="admin-inline-error" role="alert">{actionError}</p>}
  </section>;
}
