import { useCallback, useEffect, useState } from 'react';
import { formatDateTime, percent } from './climateFormat.js';

const PERIODS = [['7', 'Last 7 days'], ['30', 'Last 30 days'], ['92', 'Last 92 days']];

function CountTable({ title, counts }) {
  const entries = Object.entries(counts ?? {}).sort((a, b) => b[1] - a[1]);
  return <div className="admin-ops-card">
    <h3>{title}</h3>
    {entries.length === 0 ? <p className="admin-copy">No data.</p> : <table className="admin-table admin-table--compact">
      <caption className="sr-only">{title}</caption>
      <tbody>{entries.map(([key, value]) => <tr key={key}><th scope="row">{key}</th><td>{value}</td></tr>)}</tbody>
    </table>}
  </div>;
}

function money(value) {
  return Number.isFinite(value) ? `$${value.toFixed(4)}` : '—';
}

/** LLMOps dashboard (GET /api/ai/ops/metrics, ADMIN): aggregated counters only, no prompt or answer text. */
export default function AiOpsPage({ climate, isDemo }) {
  const [days, setDays] = useState('7');
  const [metrics, setMetrics] = useState(null);
  const [status, setStatus] = useState('loading');
  const [error, setError] = useState('');

  const load = useCallback(async () => {
    setStatus('loading');
    setError('');
    try {
      const to = new Date();
      const from = new Date(to.getTime() - Number(days) * 86_400_000);
      setMetrics(await climate.getAiMetrics({ from: from.toISOString(), to: to.toISOString() }));
      setStatus('ready');
    } catch (err) {
      setError(err?.message || 'AI metrics could not be loaded.');
      setStatus('error');
    }
  }, [climate, days]);

  useEffect(() => { void load(); }, [load]);

  const hitl = metrics?.hitl;
  return <section className="admin-panel" aria-labelledby="aiops-title">
    <div className="admin-panel__heading">
      <div><p className="admin-eyebrow">LLMOps</p><h2 id="aiops-title">AI operations</h2></div>
      <label className="admin-filter"><span className="sr-only">Metrics period</span><select aria-label="Metrics period" value={days} onChange={(e) => setDays(e.target.value)}>{PERIODS.map(([value, label]) => <option key={value} value={value}>{label}</option>)}</select></label>
    </div>
    <p className="admin-copy">{isDemo ? 'Demo figures only.' : 'Aggregated from the AI run traces.'} The traces store no question, answer, prompt text or raw user identifier.</p>
    {status === 'loading' && <div className="admin-state" role="status">Loading AI metrics…</div>}
    {status === 'error' && <div className="admin-state admin-state--error" role="alert"><span>{error}</span><button type="button" onClick={() => void load()}>Retry</button></div>}
    {status === 'ready' && metrics && <>
      {metrics.truncated && <p className="admin-inline-error" role="note">Only the most recent runs of this period were aggregated (limit reached).</p>}
      <div className="admin-metrics">
        <article className="admin-metric"><span>Runs</span><strong>{metrics.runs}</strong><small>{formatDateTime(metrics.from)} → {formatDateTime(metrics.to)}</small></article>
        <article className="admin-metric"><span>Error rate</span><strong>{percent(metrics.errorRate)}</strong><small>Keyword fallback {percent(metrics.keywordFallbackRate)}</small></article>
        <article className="admin-metric"><span>Latency p50 / p95</span><strong>{metrics.latencyP50Ms ?? '—'} / {metrics.latencyP95Ms ?? '—'} ms</strong><small>End-to-end per run</small></article>
        <article className="admin-metric"><span>Tokens in / out</span><strong>{metrics.inputTokens ?? 0} / {metrics.outputTokens ?? 0}</strong><small>Estimated cost {money(metrics.estimatedCost)}</small></article>
        <article className="admin-metric"><span>Feedback</span><strong>👍 {metrics.feedbackUp ?? 0} · 👎 {metrics.feedbackDown ?? 0}</strong><small>Rate {percent(metrics.feedbackRate)} · positive {percent(metrics.positiveFeedbackRate)} · from HITL {metrics.feedbackFromHitl ?? 0}</small></article>
      </div>
      <div className="admin-ops-grid">
        <CountTable title="Runs by kind" counts={metrics.byKind} />
        <CountTable title="Runs by mode" counts={metrics.byMode} />
        <CountTable title="Runs by outcome" counts={metrics.byOutcome} />
        <CountTable title="Runs by prompt version" counts={metrics.byPrompt} />
      </div>
      <h3>Per day</h3>
      {metrics.perDay?.length ? <div className="admin-table-wrap"><table className="admin-table">
        <caption className="sr-only">AI runs per day</caption>
        <thead><tr><th scope="col">Day</th><th scope="col">Runs</th><th scope="col">Errors</th><th scope="col">Input tokens</th><th scope="col">Output tokens</th><th scope="col">Estimated cost</th></tr></thead>
        <tbody>{metrics.perDay.map((d) => <tr key={d.day}><td>{d.day}</td><td>{d.runs}</td><td>{d.errors}</td><td>{d.inputTokens}</td><td>{d.outputTokens}</td><td>{money(d.estimatedCost)}</td></tr>)}</tbody>
      </table></div> : <p className="admin-copy">No runs in this period.</p>}
      <h3>MCP tools</h3>
      {Object.keys(metrics.tools ?? {}).length ? <div className="admin-table-wrap"><table className="admin-table">
        <caption className="sr-only">MCP tool calls</caption>
        <thead><tr><th scope="col">Tool</th><th scope="col">Calls</th><th scope="col">Errors</th><th scope="col">Average latency</th></tr></thead>
        <tbody>{Object.entries(metrics.tools).map(([name, t]) => <tr key={name}><td>{name}</td><td>{t.calls}</td><td>{t.errors}</td><td>{Number.isFinite(t.averageLatencyMs) ? `${Math.round(t.averageLatencyMs)} ms` : '—'}</td></tr>)}</tbody>
      </table></div> : <p className="admin-copy">No tool calls in this period.</p>}
      <h3>Human decisions (HITL)</h3>
      {metrics.hitlNote && <p className="admin-inline-error" role="note">{metrics.hitlNote}</p>}
      {hitl ? <>
        <div className="admin-table-wrap"><table className="admin-table admin-table--compact">
          <caption className="sr-only">HITL decision summary</caption>
          <tbody>
            <tr><th scope="row">Proposals</th><td>{hitl.proposals}{hitl.truncated ? ' (truncated)' : ''}</td></tr>
            <tr><th scope="row">Decided</th><td>{hitl.decided}</td></tr>
            <tr><th scope="row">Approval rate</th><td>{percent(hitl.approvalRate)}</td></tr>
            <tr><th scope="row">Modification rate</th><td>{percent(hitl.modificationRate)}</td></tr>
            <tr><th scope="row">Rejection rate</th><td>{percent(hitl.rejectionRate)}</td></tr>
            <tr><th scope="row">Median decision time</th><td>{Number.isFinite(hitl.medianDecisionSeconds) ? `${Math.round(hitl.medianDecisionSeconds)} s` : '—'}</td></tr>
            <tr><th scope="row">Expired / blocked</th><td>{hitl.expired ?? 0} / {hitl.blocked ?? 0}</td></tr>
          </tbody>
        </table></div>
        <div className="admin-ops-grid">
          <CountTable title="Proposals by origin" counts={hitl.byOrigin} />
          <CountTable title="Proposals by state" counts={hitl.byState} />
          <CountTable title="Rejection reasons" counts={Object.fromEntries((hitl.rejectionReasons ?? []).map((r) => [r.reason, r.count]))} />
        </div>
      </> : !metrics.hitlNote && <p className="admin-copy">No HITL data.</p>}
    </>}
  </section>;
}
