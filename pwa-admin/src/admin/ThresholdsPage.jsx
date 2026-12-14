import { useCallback, useEffect, useState } from 'react';
import { THRESHOLD_PROPERTIES, THRESHOLD_UNITS, defaultThresholds, validateThresholds } from './services/thresholds.js';
import { PROPERTY_LABELS, formatDateTime } from './climateFormat.js';

const FIELDS = [
  ['min', 'Minimum'],
  ['target', 'Target'],
  ['max', 'Maximum'],
  ['hysteresis', 'Hysteresis'],
  ['maxRatePerHour', 'Max change per hour'],
  ['consecutiveBreaches', 'Readings before alert'],
];

const toForm = (threshold) => Object.fromEntries([
  ['property', threshold.property],
  ...FIELDS.map(([key]) => [key, threshold[key] == null ? '' : String(threshold[key])]),
]);

/** Zone thresholds (GET/PUT /api/zones/{zoneId}/thresholds), checked with the CORE rules before saving. */
export default function ThresholdsPage({ climate, zones, isDemo }) {
  const registered = zones.filter((zone) => !zone.unregistered);
  const [zoneId, setZoneId] = useState(registered[0]?.zoneId ?? '');
  const [rows, setRows] = useState([]);
  const [meta, setMeta] = useState({});
  const [status, setStatus] = useState('idle');
  const [error, setError] = useState('');
  const [formError, setFormError] = useState('');
  const [notice, setNotice] = useState('');
  const [saving, setSaving] = useState(false);

  useEffect(() => {
    if (!zoneId && registered[0]) setZoneId(registered[0].zoneId);
  }, [zoneId, registered]);

  const load = useCallback(async () => {
    if (!zoneId) return;
    setStatus('loading');
    setError('');
    setFormError('');
    try {
      const saved = await climate.getThresholds(zoneId);
      setRows(saved.thresholds.map(toForm));
      setMeta(Object.fromEntries(saved.thresholds.map((t) => [t.property, t])));
      setStatus('ready');
    } catch (err) {
      setError(err?.message || 'Thresholds could not be loaded.');
      setStatus('error');
    }
  }, [climate, zoneId]);

  useEffect(() => { void load(); }, [load]);

  const missing = THRESHOLD_PROPERTIES.filter((property) => !rows.some((row) => row.property === property));

  function update(property, key, value) {
    setRows((items) => items.map((row) => (row.property === property ? { ...row, [key]: value } : row)));
  }

  function addProperty(property) {
    const defaults = defaultThresholds(zoneId).find((t) => t.property === property);
    setRows((items) => [...items, toForm(defaults)]);
  }

  async function save(event) {
    event.preventDefault();
    if (saving) return;
    setFormError('');
    setNotice('');
    let values;
    try {
      values = validateThresholds(rows);
    } catch (err) {
      setFormError(err.message);
      return;
    }
    setSaving(true);
    try {
      const saved = await climate.saveThresholds(zoneId, values);
      setRows(saved.thresholds.map(toForm));
      setMeta(Object.fromEntries(saved.thresholds.map((t) => [t.property, t])));
      setNotice(isDemo
        ? `${zoneId} thresholds validated in the demo. Nothing was sent to a server.`
        : `${zoneId} thresholds saved on the server. New measurements are evaluated with these values.`);
    } catch (err) {
      setFormError(err?.message || 'The thresholds could not be saved.');
    } finally {
      setSaving(false);
    }
  }

  return <section className="admin-panel" aria-labelledby="thresholds-title">
    <div className="admin-panel__heading">
      <div><p className="admin-eyebrow">Conservation limits</p><h2 id="thresholds-title">Threshold management</h2></div>
      <label className="admin-filter"><span className="sr-only">Threshold zone</span><select aria-label="Threshold zone" value={zoneId} onChange={(e) => { setZoneId(e.target.value); setNotice(''); }}>{registered.map((z) => <option key={z.zoneId} value={z.zoneId}>{z.zoneId}</option>)}</select></label>
    </div>
    <p className="admin-copy">Alerts open after the given number of consecutive readings outside [min, max] and close inside [min + hysteresis, max − hysteresis]. The target is used by the climate policy. Physical limits: temperature −40 to 85 °C, humidity 0 to 100 %.</p>
    {registered.length === 0 && <div className="admin-empty"><strong>No registered zones</strong><span>Create a zone record on the Zones page first.</span></div>}
    {status === 'loading' && <div className="admin-state" role="status">Loading thresholds…</div>}
    {status === 'error' && <div className="admin-state admin-state--error" role="alert"><span>{error}</span><button type="button" onClick={() => void load()}>Retry</button></div>}
    {status === 'ready' && <form noValidate onSubmit={save} aria-label={`Thresholds for ${zoneId}`}>
      {rows.length === 0 && <div className="admin-empty"><strong>No thresholds stored for {zoneId}</strong><span>Add a property below; it starts from the DEV defaults.</span></div>}
      {rows.length > 0 && <div className="admin-table-wrap"><table className="admin-table">
        <caption className="sr-only">Editable thresholds for {zoneId}</caption>
        <thead><tr><th scope="col">Measurement</th>{FIELDS.map(([key, label]) => <th key={key} scope="col">{label}</th>)}<th scope="col">Last change</th></tr></thead>
        <tbody>{rows.map((row) => <tr key={row.property}>
          <th scope="row">{PROPERTY_LABELS[row.property] ?? row.property} ({THRESHOLD_UNITS[row.property]})</th>
          {FIELDS.map(([key, label]) => <td key={key}><input
            className="admin-number-input"
            type="number"
            step={key === 'consecutiveBreaches' ? 1 : 0.1}
            aria-label={`${row.property} ${label}`}
            value={row[key]}
            onChange={(e) => update(row.property, key, e.target.value)}
          /></td>)}
          <td>{meta[row.property]?.updatedAt ? `${formatDateTime(meta[row.property].updatedAt)} · ${meta[row.property].updatedBy ?? ''}` : '—'}</td>
        </tr>)}</tbody>
      </table></div>}
      <div className="admin-actions">
        {missing.map((property) => <button key={property} type="button" className="admin-button admin-button--quiet" onClick={() => addProperty(property)}>Add {property} threshold</button>)}
        <button type="button" className="admin-button admin-button--quiet" onClick={() => void load()} disabled={saving}>Discard changes</button>
        <button type="submit" className="admin-button" disabled={saving || rows.length === 0}>{saving ? 'Saving…' : 'Save thresholds'}</button>
      </div>
    </form>}
    {formError && <p className="admin-inline-error" role="alert">{formError}</p>}
    {notice && <p className="admin-notice" role="status">{notice}</p>}
  </section>;
}
