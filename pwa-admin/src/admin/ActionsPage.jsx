import { useCallback, useEffect, useRef, useState } from 'react';
import {
  ACTIVE_PROPOSAL_STATES,
  PROPERTY_LABELS,
  STALE_AFTER_MS,
  describeEffect,
  formatAge,
  formatDateTime,
  formatTrend,
  hourlyTrend,
  newIdempotencyKey,
  remaining,
} from './climateFormat.js';

const STATE_FILTERS = ['PENDING', 'APPROVED', 'QUEUED', 'EXECUTING', 'DONE', 'FAILED', 'REJECTED', 'EXPIRED', 'CANCELLED', 'BLOCKED'];
const TIMELINE = ['QUEUED', 'EXECUTING', 'DONE'];
const POLL_MS = 5000;

function useNow(intervalMs = 1000) {
  const [now, setNow] = useState(() => Date.now());
  useEffect(() => {
    const id = setInterval(() => setNow(Date.now()), intervalMs);
    return () => clearInterval(id);
  }, [intervalMs]);
  return now;
}

/** Human-in-the-loop page: zone kill switch, proposal list and the decision card. */
export default function ActionsPage({ climate, zones, isDemo, onPendingChange }) {
  const [stateFilter, setStateFilter] = useState('PENDING');
  const [zoneFilter, setZoneFilter] = useState('all');
  const [proposals, setProposals] = useState([]);
  const [status, setStatus] = useState('loading');
  const [error, setError] = useState('');
  const [selectedId, setSelectedId] = useState(null);

  const load = useCallback(async () => {
    setStatus('loading');
    setError('');
    try {
      const items = await climate.getProposals({
        zoneId: zoneFilter === 'all' ? undefined : zoneFilter,
        state: stateFilter === 'all' ? undefined : stateFilter,
      });
      setProposals([...items].sort((a, b) => String(b.createdAt ?? '').localeCompare(String(a.createdAt ?? ''))));
      setStatus('ready');
    } catch (err) {
      setError(err?.message || 'Proposals could not be loaded.');
      setStatus('error');
    }
  }, [climate, zoneFilter, stateFilter]);

  useEffect(() => { void load(); }, [load]);

  function decided() {
    void load();
    onPendingChange?.();
  }

  return <>
    <ZoneControlPanel climate={climate} zones={zones} isDemo={isDemo} />
    <section className="admin-panel" aria-labelledby="actions-title">
      <div className="admin-panel__heading">
        <div><p className="admin-eyebrow">Human in the loop</p><h2 id="actions-title">Climate action proposals</h2></div>
        <button type="button" className="admin-button admin-button--quiet" onClick={() => void load()} disabled={status === 'loading'}>Refresh</button>
      </div>
      <p className="admin-copy">Nothing is executed without an explicit ADMIN approval. Only simulated actuators (sim-*) can be controlled in this release.</p>
      <div className="admin-toolbar">
        <label className="admin-filter"><span className="sr-only">Proposal state</span><select aria-label="Proposal state" value={stateFilter} onChange={(e) => setStateFilter(e.target.value)}><option value="all">All states</option>{STATE_FILTERS.map((s) => <option key={s} value={s}>{s}</option>)}</select></label>
        <label className="admin-filter"><span className="sr-only">Proposal zone</span><select aria-label="Proposal zone" value={zoneFilter} onChange={(e) => setZoneFilter(e.target.value)}><option value="all">All zones</option>{zones.map((z) => <option key={z.zoneId} value={z.zoneId}>{z.zoneId}</option>)}</select></label>
      </div>
      {status === 'loading' && <div className="admin-state" role="status">Loading proposals…</div>}
      {status === 'error' && <div className="admin-state admin-state--error" role="alert"><span>{error}</span><button type="button" onClick={() => void load()}>Retry</button></div>}
      {status === 'ready' && (proposals.length === 0
        ? <div className="admin-empty"><strong>No proposals match these filters</strong><span>The policy engine or the assistant creates a proposal when a zone leaves its thresholds.</span></div>
        : <div className="admin-table-wrap"><table className="admin-table">
          <caption className="sr-only">Climate action proposals</caption>
          <thead><tr><th scope="col">Zone</th><th scope="col">Actuator</th><th scope="col">Parameters</th><th scope="col">Origin</th><th scope="col">State</th><th scope="col">Created</th><th scope="col">Details</th></tr></thead>
          <tbody>{proposals.map((p) => <tr key={p.proposalId}>
            <td>{p.zoneId}</td>
            <td>{p.deviceId ?? '—'}</td>
            <td>{p.parameters?.mode ?? '—'} · {p.parameters?.targetTemperature ?? '—'} °C</td>
            <td>{p.origin ?? '—'}</td>
            <td>{p.state}</td>
            <td>{formatDateTime(p.createdAt)}</td>
            <td><button type="button" className="admin-button admin-button--quiet" aria-expanded={selectedId === p.proposalId} onClick={() => setSelectedId((id) => (id === p.proposalId ? null : p.proposalId))}>{selectedId === p.proposalId ? 'Close' : `Review ${p.proposalId}`}</button></td>
          </tr>)}</tbody>
        </table></div>)}
      {selectedId && <DecisionCard key={selectedId} climate={climate} proposalId={selectedId} isDemo={isDemo} onDecided={decided} />}
    </section>
  </>;
}

/** Kill switch: stopping a zone blocks every approval and dispatch for it until an ADMIN resumes it. */
function ZoneControlPanel({ climate, zones, isDemo }) {
  const registered = zones.filter((zone) => !zone.unregistered);
  const [controls, setControls] = useState({});
  const [error, setError] = useState('');
  const [confirming, setConfirming] = useState(null);
  const [busy, setBusy] = useState(false);
  const [notice, setNotice] = useState('');
  const zoneKey = registered.map((zone) => zone.zoneId).join(',');

  useEffect(() => {
    let active = true;
    setError('');
    Promise.all(zoneKey.split(',').filter(Boolean).map((zoneId) => climate.getZoneControl(zoneId)))
      .then((items) => { if (active) setControls(Object.fromEntries(items.map((c) => [c.zoneId, c]))); })
      .catch((err) => { if (active) setError(err?.message || 'Zone control status could not be loaded.'); });
    return () => { active = false; };
  }, [climate, zoneKey]);

  async function confirm() {
    if (!confirming || busy) return;
    setBusy(true);
    setError('');
    try {
      const { zoneId, stop } = confirming;
      const saved = stop ? await climate.stopZone(zoneId) : await climate.resumeZone(zoneId);
      setControls((items) => ({ ...items, [zoneId]: saved }));
      setNotice(`${zoneId}: control ${stop ? 'stopped' : 'resumed'}${isDemo ? ' in the demo (nothing sent to a server)' : ' on the server'}.`);
      setConfirming(null);
    } catch (err) {
      setError(err?.message || 'The zone control could not be changed.');
    } finally {
      setBusy(false);
    }
  }

  return <section className="admin-panel" aria-labelledby="kill-switch-title">
    <div className="admin-panel__heading"><div><p className="admin-eyebrow">Safety</p><h2 id="kill-switch-title">Zone control (kill switch)</h2></div></div>
    {registered.length === 0 && <div className="admin-empty"><strong>No registered zones</strong><span>Create a zone record first.</span></div>}
    <ul className="admin-control-list">
      {registered.map((zone) => {
        const control = controls[zone.zoneId];
        return <li key={zone.zoneId}>
          <strong>{zone.zoneId}</strong>
          <span>{control ? (control.stopped ? 'Stopped: no command is dispatched' : 'Active') : 'Status unknown'}{control?.globallyDisabled ? ' · control disabled globally' : ''}</span>
          {control && <button type="button" className={`admin-button${control.stopped ? '' : ' admin-button--danger'}`} disabled={busy} onClick={() => setConfirming({ zoneId: zone.zoneId, stop: !control.stopped })}>{control.stopped ? `Resume control in ${zone.zoneId}` : `Stop control in ${zone.zoneId}`}</button>}
        </li>;
      })}
    </ul>
    {confirming && <div className="admin-dialog" role="dialog" aria-modal="true" aria-labelledby="kill-switch-confirm-title">
      <h3 id="kill-switch-confirm-title">{confirming.stop ? `Stop climate control in ${confirming.zoneId}?` : `Resume climate control in ${confirming.zoneId}?`}</h3>
      <p>{confirming.stop
        ? 'Queued commands are cancelled and no approval can be executed in this zone until control is resumed.'
        : 'Approved proposals can be executed again in this zone. Pending proposals still need an ADMIN decision.'}</p>
      <div className="admin-actions">
        <button type="button" className="admin-button admin-button--quiet" onClick={() => setConfirming(null)} disabled={busy}>Cancel</button>
        <button type="button" className={`admin-button${confirming.stop ? ' admin-button--danger' : ''}`} onClick={() => void confirm()} disabled={busy}>{busy ? 'Saving…' : confirming.stop ? 'Confirm stop' : 'Confirm resume'}</button>
      </div>
    </div>}
    {notice && <p className="admin-notice" role="status">{notice}</p>}
    {error && <p className="admin-inline-error" role="alert">{error}</p>}
  </section>;
}

function DecisionCard({ climate, proposalId, isDemo, onDecided }) {
  const now = useNow();
  const [proposal, setProposal] = useState(null);
  const [loadError, setLoadError] = useState('');
  const [context, setContext] = useState({ status: 'loading', latest: [], trends: {}, alert: null, bounds: null });
  const [explaining, setExplaining] = useState(false);
  const [explainError, setExplainError] = useState('');
  const [busy, setBusy] = useState(false);
  const [decisionError, setDecisionError] = useState('');
  const [notice, setNotice] = useState('');
  const [mode, setMode] = useState(null);
  const [modified, setModified] = useState({ mode: 'cool', targetTemperature: '' });
  const [reason, setReason] = useState('');
  // One key per decision kind: a double click or a retry of the same decision is executed once.
  const keys = useRef({ approve: newIdempotencyKey(`approve-${proposalId}`), modify: null, reject: newIdempotencyKey(`reject-${proposalId}`) });

  const loadProposal = useCallback(async () => {
    try {
      const loaded = await climate.getProposal(proposalId);
      setProposal(loaded);
      setLoadError('');
      return loaded;
    } catch (err) {
      setLoadError(err?.message || 'The proposal could not be loaded.');
      return null;
    }
  }, [climate, proposalId]);

  useEffect(() => {
    let active = true;
    (async () => {
      const loaded = await loadProposal();
      if (!active || !loaded) return;
      setModified({ mode: loaded.parameters?.mode ?? 'cool', targetTemperature: String(loaded.parameters?.targetTemperature ?? '') });
      try {
        const [latest, alerts, thresholds] = await Promise.all([
          climate.getLatestMeasurements(loaded.zoneId),
          loaded.alertId ? climate.getAlerts({ zoneId: loaded.zoneId }) : Promise.resolve([]),
          climate.getThresholds(loaded.zoneId).catch(() => null),
        ]);
        const from = new Date(Date.now() - 3_600_000).toISOString();
        const to = new Date().toISOString();
        const series = await Promise.all(latest.map((m) => (m.deviceId
          ? climate.getMeasurements({ deviceId: m.deviceId, property: m.property, from, to, limit: 200 }).catch(() => [])
          : Promise.resolve([]))));
        const temperature = thresholds?.thresholds?.find((t) => t.property === 'temperature');
        if (active) {
          setContext({
            status: 'ready',
            latest,
            trends: Object.fromEntries(latest.map((m, index) => [m.property, hourlyTrend(series[index])])),
            alert: alerts.find((a) => a.alertId === loaded.alertId) ?? null,
            bounds: temperature ? { min: temperature.min, max: temperature.max } : null,
          });
        }
      } catch (err) {
        if (active) setContext((c) => ({ ...c, status: 'error', error: err?.message || 'Measurements could not be loaded.' }));
      }
    })();
    return () => { active = false; };
  }, [climate, loadProposal]);

  // While the approved commands run, follow the execution until a final state.
  const following = proposal && ACTIVE_PROPOSAL_STATES.includes(proposal.state);
  useEffect(() => {
    if (!following) return undefined;
    const id = setInterval(() => { void loadProposal(); }, POLL_MS);
    return () => clearInterval(id);
  }, [following, loadProposal]);

  if (loadError && !proposal) {
    return <div className="admin-decision" role="alert"><p className="admin-inline-error">{loadError}</p><button type="button" className="admin-button admin-button--quiet" onClick={() => void loadProposal()}>Retry</button></div>;
  }
  if (!proposal) return <div className="admin-decision" role="status">Loading proposal…</div>;

  const left = remaining(proposal.expiresAt, now);
  const decidable = proposal.state === 'PENDING' && left !== null;
  const simulated = typeof proposal.deviceId === 'string' && proposal.deviceId.startsWith('sim-');

  async function decide(kind) {
    if (busy) return;
    setDecisionError('');
    setNotice('');
    let call;
    if (kind === 'reject') {
      const trimmed = reason.trim();
      if (!trimmed || trimmed.length > 500) { setDecisionError('A rejection reason is required (1 to 500 characters).'); return; }
      call = () => climate.rejectProposal(proposalId, { reason: trimmed, idempotencyKey: keys.current.reject });
    } else if (kind === 'modify') {
      const target = Number(modified.targetTemperature);
      if (!['cool', 'heat'].includes(modified.mode)) { setDecisionError('Mode must be cool or heat.'); return; }
      if (modified.targetTemperature === '' || !Number.isFinite(target)) { setDecisionError('Enter a target temperature.'); return; }
      if (context.bounds && (target < context.bounds.min || target > context.bounds.max)) {
        setDecisionError(`The target temperature must stay within [${context.bounds.min} ; ${context.bounds.max}] °C.`);
        return;
      }
      const parameters = { mode: modified.mode, targetTemperature: Math.round(target * 10) / 10 };
      const signature = JSON.stringify(parameters);
      if (keys.current.modifySignature !== signature) {
        keys.current.modify = newIdempotencyKey(`modify-${proposalId}`);
        keys.current.modifySignature = signature;
      }
      call = () => climate.approveProposal(proposalId, { idempotencyKey: keys.current.modify, parameters });
    } else {
      call = () => climate.approveProposal(proposalId, { idempotencyKey: keys.current.approve });
    }
    setBusy(true);
    try {
      const saved = await call();
      setProposal(saved);
      setMode(null);
      setNotice(`${proposalId}: ${saved.state}${isDemo ? ' in the demo. Nothing was sent to a server or an actuator.' : '.'}`);
      onDecided?.();
    } catch (err) {
      setDecisionError(err?.message || 'The decision could not be saved.');
      if (err?.status === 404 || err?.status === 409) void loadProposal();
    } finally {
      setBusy(false);
    }
  }

  async function explain() {
    if (explaining) return;
    setExplaining(true);
    setExplainError('');
    try {
      const result = await climate.explainProposal(proposalId);
      setProposal((p) => ({ ...p, agentExplanation: result.explanation, sources: result.sources ?? [], explainedAt: result.explainedAt }));
    } catch (err) {
      setExplainError(err?.message || 'The explanation is not available. You can still decide without it.');
    } finally {
      setExplaining(false);
    }
  }

  const reached = TIMELINE.indexOf(proposal.state === 'FAILED' ? 'EXECUTING' : proposal.state);

  return <article className="admin-decision" aria-labelledby={`decision-${proposalId}`}>
    <div className="admin-panel__heading">
      <div><p className="admin-eyebrow">Decision card · {proposal.origin ?? 'POLICY'}</p><h3 id={`decision-${proposalId}`}>{proposal.zoneId} · {proposal.deviceId ?? 'actuator'} · {proposal.state}</h3></div>
      <span className={`admin-status admin-status--${decidable ? 'pending' : 'active'}`}>{decidable ? `Expires in ${left}` : proposal.state === 'PENDING' ? 'Expired' : proposal.state}</span>
    </div>

    <div className="admin-decision__grid">
      <section aria-label="Current situation">
        <h4>Current situation</h4>
        {context.status === 'loading' && <p role="status">Loading measurements…</p>}
        {context.status === 'error' && <p className="admin-inline-error">{context.error}</p>}
        {context.status === 'ready' && (context.latest.length === 0
          ? <p>No recent measurement for this zone.</p>
          : <ul>{context.latest.map((m) => {
            const stale = now - Date.parse(m.observedAt) > STALE_AFTER_MS;
            return <li key={`${m.deviceId}-${m.property}`}>
              <strong>{PROPERTY_LABELS[m.property] ?? m.property}: {m.value} {m.unit}</strong>
              {' '}— {formatTrend(context.trends[m.property], m.unit)}
              <small className={stale ? 'admin-stale' : undefined}> · measured {formatAge(m.observedAt, now)}{stale ? ' (stale data)' : ''} by {m.deviceId}</small>
            </li>;
          })}</ul>)}
        {context.alert
          ? <p>Threshold exceeded since {formatDateTime(context.alert.openedAt)} ({formatAge(context.alert.openedAt, now)}) · alert {context.alert.state}, {context.alert.severity}.</p>
          : proposal.alertId ? <p>Linked alert {proposal.alertId} (no longer listed).</p> : <p>No linked alert.</p>}
      </section>

      <section aria-label="What will happen">
        <h4>What will happen</h4>
        <dl className="admin-detail-grid">
          <div><dt>Mode</dt><dd>{proposal.parameters?.mode ?? '—'}</dd></div>
          <div><dt>Target temperature</dt><dd>{proposal.parameters?.targetTemperature ?? '—'} °C</dd></div>
          <div><dt>Ramp limit</dt><dd>{proposal.parameters?.rampLimitPerHour ?? '—'} °C/h</dd></div>
          <div><dt>Actuator</dt><dd>{proposal.deviceId ?? '—'}{simulated ? ' (simulated)' : ''}</dd></div>
        </dl>
        <p>{describeEffect(proposal)}</p>
      </section>
    </div>

    <section aria-label="Why">
      <h4>Policy rationale</h4>
      <p>{proposal.rationale ?? 'No rationale recorded.'}</p>
      {proposal.requestReason && <p><strong>Requested by the assistant:</strong> {proposal.requestReason}</p>}
      <h4>Risks</h4>
      {proposal.risks?.length ? <ul>{proposal.risks.map((risk) => <li key={risk}>{risk}</li>)}</ul> : <p>No specific risk computed by the policy.</p>}
      <h4>Agent explanation</h4>
      {proposal.agentExplanation
        ? <><p className="admin-explanation">{proposal.agentExplanation}</p>
          {proposal.sources?.length > 0 && <p><small>Sources: {proposal.sources.join(' ; ')}</small></p>}
          <p><small>Decision support only: the explanation never changes the parameters.</small></p></>
        : <p>No explanation requested yet.</p>}
      <button type="button" className="admin-button admin-button--quiet" onClick={() => void explain()} disabled={explaining}>{explaining ? 'Asking the AI…' : 'Demander une explication à l’IA'}</button>
      {explainError && <p className="admin-inline-error" role="alert">{explainError}</p>}
    </section>

    {decidable && <section aria-label="Decision" className="admin-decision__actions">
      <h4>Decision</h4>
      <div className="admin-actions">
        <button type="button" className="admin-button" disabled={busy} onClick={() => void decide('approve')}>{busy && mode === null ? 'Saving…' : 'Approve'}</button>
        <button type="button" className="admin-button admin-button--quiet" disabled={busy} aria-expanded={mode === 'modify'} onClick={() => setMode((m) => (m === 'modify' ? null : 'modify'))}>Modify</button>
        <button type="button" className="admin-button admin-button--quiet" disabled={busy} aria-expanded={mode === 'reject'} onClick={() => setMode((m) => (m === 'reject' ? null : 'reject'))}>Reject</button>
      </div>
      {mode === 'modify' && <form className="admin-form" noValidate onSubmit={(e) => { e.preventDefault(); void decide('modify'); }}>
        <label>Mode<select aria-label="Mode" value={modified.mode} onChange={(e) => setModified((m) => ({ ...m, mode: e.target.value }))}><option value="cool">cool</option><option value="heat">heat</option></select></label>
        <label>Target temperature (°C)<input aria-label="Target temperature (°C)" type="number" step="0.1" min={context.bounds?.min} max={context.bounds?.max} value={modified.targetTemperature} onChange={(e) => setModified((m) => ({ ...m, targetTemperature: e.target.value }))} /></label>
        {context.bounds && <small>Allowed by the zone thresholds: {context.bounds.min} to {context.bounds.max} °C (CORE may narrow it further).</small>}
        <button type="submit" className="admin-button" disabled={busy}>{busy ? 'Saving…' : 'Approve with these parameters'}</button>
      </form>}
      {mode === 'reject' && <form className="admin-form" onSubmit={(e) => { e.preventDefault(); void decide('reject'); }}>
        <label>Rejection reason (required)<textarea aria-label="Rejection reason (required)" value={reason} maxLength={500} rows={2} onChange={(e) => setReason(e.target.value)} /></label>
        <button type="submit" className="admin-button admin-button--danger" disabled={busy || reason.trim() === ''}>{busy ? 'Saving…' : 'Confirm rejection'}</button>
      </form>}
    </section>}
    {decisionError && <p className="admin-inline-error" role="alert">{decisionError}</p>}
    {notice && <p className="admin-notice" role="status">{notice}</p>}

    <section aria-label="Execution timeline">
      <h4>Execution timeline</h4>
      <ol className="admin-timeline">
        <li className="is-done">Created {formatDateTime(proposal.createdAt)}</li>
        {(proposal.decisions ?? []).map((d, index) => <li key={index} className="is-done">{d.decision} by {d.by ?? 'system'} · {formatDateTime(d.at)}{d.reason ? ` · “${d.reason}”` : ''}</li>)}
        {TIMELINE.map((step, index) => {
          const failed = proposal.state === 'FAILED' && step === 'DONE';
          return <li key={step} className={failed ? 'is-failed' : reached >= index ? 'is-done' : ''}>{failed ? 'FAILED' : step}</li>;
        })}
      </ol>
      {proposal.commands?.length > 0 && <ul className="admin-command-list">{proposal.commands.map((c) => <li key={c.commandId}>{c.seq}. {c.action}({String(c.input)}) · {c.state}{c.ackStatus ? ` · ack ${c.ackStatus}` : ''}{c.ackReason ? ` (${c.ackReason})` : ''}{c.appliedAt ? ` · applied ${formatDateTime(c.appliedAt)}` : ''}</li>)}</ul>}
      {proposal.executionResult && <p><strong>Verified effect:</strong> {proposal.executionResult}{proposal.verifiedAt ? ` (${formatDateTime(proposal.verifiedAt)})` : ''}</p>}
      {following && <p role="status"><small>Following the execution…</small></p>}
    </section>
  </article>;
}
