import React from 'react';
import { cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AdminApp from './AdminApp.jsx';
import { createMockDataSource } from './services/adminDataSource.js';
import { fakeApi, openPage, renderApi } from './test-utils/fakeAdminApi.jsx';

afterEach(() => {
  cleanup();
  window.location.hash = '';
});

async function openReview(proposalId = 'prop-1') {
  await openPage('Actions');
  fireEvent.click(await screen.findByRole('button', { name: `Review ${proposalId}` }));
  return screen.findByRole('article', { name: new RegExp(`salle-0\\d · sim-hvac`) });
}

describe('Alerts page (API mode)', () => {
  it('lists open alerts, critical first, and acknowledges one', async () => {
    const api = renderApi();
    await screen.findByText('Live admin workspace');
    await openPage('Alerts');
    const table = await screen.findByRole('table', { name: 'Climate alerts' });
    const rows = within(table).getAllByRole('row');
    expect(rows[1].textContent).toMatch(/CRITICAL.*salle-02/);
    expect(api.getAlerts).toHaveBeenCalledWith({ zoneId: undefined, state: 'OPEN' });

    fireEvent.click(within(rows[2]).getByRole('button', { name: 'Acknowledge' }));
    expect(await screen.findByText(/alert-1 acknowledged on the server/)).toBeTruthy();
    expect(api.acknowledgeAlert).toHaveBeenCalledWith('alert-1');
    expect(screen.queryByText('Temperature above 24 °C')).toBeNull();
  });

  it('filters by severity and shows an error state with retry', async () => {
    const api = fakeApi({ getAlerts: vi.fn().mockRejectedValueOnce(new Error('A backend service is unavailable. Try again later.')) });
    renderApi(api);
    await screen.findByText('Live admin workspace');
    await openPage('Alerts');
    expect((await screen.findByRole('alert')).textContent).toMatch(/A backend service is unavailable/);
    api.getAlerts.mockResolvedValue([{ alertId: 'a', zoneId: 'salle-01', property: 'humidity', severity: 'WARNING', state: 'OPEN' }]);
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(await screen.findByRole('table', { name: 'Climate alerts' })).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Alert severity'), { target: { value: 'CRITICAL' } });
    expect(await screen.findByText('No alerts match these filters')).toBeTruthy();
  });

  it('reports a failed acknowledgement', async () => {
    renderApi(fakeApi({ acknowledgeAlert: vi.fn(async () => { throw Object.assign(new Error('This action requires an administrator account.'), { status: 403 }); }) }));
    await screen.findByText('Live admin workspace');
    await openPage('Alerts');
    fireEvent.click((await screen.findAllByRole('button', { name: 'Acknowledge' }))[0]);
    expect((await screen.findByRole('alert')).textContent).toBe('This action requires an administrator account.');
  });
});

describe('Actions (HITL) page (API mode)', () => {
  it('shows a pending badge and a complete decision card', async () => {
    renderApi();
    await screen.findByText('Live admin workspace');
    expect(await screen.findByLabelText('1 pending')).toBeTruthy();
    const card = await openReview();
    expect(await within(card).findByText(/Temperature: 24.9 °C/)).toBeTruthy();
    expect(within(card).getByText(/\+0.8 °C\/h over the last hour/)).toBeTruthy();
    expect(within(card).getByText(/measured 1 min ago/)).toBeTruthy();
    expect(within(card).getByText(/Threshold exceeded since/)).toBeTruthy();
    expect(within(card).getByText(/Approving will switch sim-hvac-01 to cool mode, set the target temperature to 22.5 °C/)).toBeTruthy();
    expect(within(card).getByText('Temperature 24.9 °C above the maximum.')).toBeTruthy();
    expect(within(card).getByText('Fast cooling raises humidity')).toBeTruthy();
    expect(within(card).getByText(/Expires in 19 min|Expires in 20 min/)).toBeTruthy();
    expect(within(card).getByText(/sim-hvac-01 \(simulated\)/)).toBeTruthy();
  });

  it('approves once with an Idempotency-Key even on a double click', async () => {
    let release;
    const api = fakeApi();
    const approve = api.approveProposal;
    api.approveProposal = vi.fn((...args) => new Promise((resolve) => { release = () => resolve(approve(...args)); }));
    renderApi(api);
    await screen.findByText('Live admin workspace');
    const card = await openReview();
    const button = within(card).getByRole('button', { name: 'Approve' });
    fireEvent.click(button);
    fireEvent.click(button);
    await waitFor(() => expect(api.approveProposal).toHaveBeenCalledTimes(1));
    const [, decision] = api.approveProposal.mock.calls[0];
    expect(decision.idempotencyKey).toMatch(/^approve-prop-1:[A-Za-z0-9._:-]+$/);
    expect(decision.parameters).toBeUndefined();
    release();
    expect(await within(card).findByText(/prop-1: QUEUED\./)).toBeTruthy();
    expect(within(card).getByText(/APPROVE by admin-1/)).toBeTruthy();
  });

  it('modifies within bounds only and sends just mode and targetTemperature', async () => {
    const api = renderApi();
    await screen.findByText('Live admin workspace');
    const card = await openReview();
    await within(card).findByText(/Allowed by the zone thresholds|Temperature: 24.9/);
    fireEvent.click(within(card).getByRole('button', { name: 'Modify' }));
    fireEvent.change(within(card).getByLabelText('Target temperature (°C)'), { target: { value: '30' } });
    fireEvent.click(within(card).getByRole('button', { name: 'Approve with these parameters' }));
    expect((await within(card).findByRole('alert')).textContent).toBe('The target temperature must stay within [18 ; 24] °C.');
    expect(api.approveProposal).not.toHaveBeenCalled();

    fireEvent.change(within(card).getByLabelText('Mode'), { target: { value: 'heat' } });
    fireEvent.change(within(card).getByLabelText('Target temperature (°C)'), { target: { value: '21.04' } });
    fireEvent.click(within(card).getByRole('button', { name: 'Approve with these parameters' }));
    await waitFor(() => expect(api.approveProposal).toHaveBeenCalledTimes(1));
    const [, decision] = api.approveProposal.mock.calls[0];
    expect(decision.parameters).toEqual({ mode: 'heat', targetTemperature: 21 });
    expect(decision.idempotencyKey).toMatch(/^modify-prop-1:/);
  });

  it('requires a reason to reject and shows a server error', async () => {
    const api = fakeApi();
    api.rejectProposal = vi.fn(async () => { throw Object.assign(new Error('This proposal is no longer pending.'), { status: 409 }); });
    renderApi(api);
    await screen.findByText('Live admin workspace');
    const card = await openReview();
    fireEvent.click(within(card).getByRole('button', { name: 'Reject' }));
    expect(within(card).getByRole('button', { name: 'Confirm rejection' }).disabled).toBe(true);
    fireEvent.change(within(card).getByLabelText('Rejection reason (required)'), { target: { value: '  Visitors in the room  ' } });
    fireEvent.click(within(card).getByRole('button', { name: 'Confirm rejection' }));
    expect((await within(card).findByRole('alert')).textContent).toBe('This proposal is no longer pending.');
    expect(api.rejectProposal.mock.calls[0][1].reason).toBe('Visitors in the room');
  });

  it('asks the AI for an explanation and keeps deciding possible when it fails', async () => {
    const api = fakeApi();
    renderApi(api);
    await screen.findByText('Live admin workspace');
    const card = await openReview();
    fireEvent.click(within(card).getByRole('button', { name: 'Demander une explication à l’IA' }));
    expect(await within(card).findByText('Cooling brings the room back within its range.')).toBeTruthy();
    expect(within(card).getByText('Sources: Guide climat')).toBeTruthy();

    api.explainProposal.mockRejectedValueOnce(new Error('A backend service is unavailable. Try again later.'));
    fireEvent.click(within(card).getByRole('button', { name: 'Demander une explication à l’IA' }));
    expect((await within(card).findByRole('alert')).textContent).toMatch(/unavailable/);
    expect(within(card).getByRole('button', { name: 'Approve' }).disabled).toBe(false);
  });

  it('shows the execution timeline and the verified effect of a finished proposal', async () => {
    renderApi();
    await screen.findByText('Live admin workspace');
    await openPage('Actions');
    fireEvent.change(await screen.findByLabelText('Proposal state'), { target: { value: 'DONE' } });
    fireEvent.click(await screen.findByRole('button', { name: 'Review prop-0' }));
    expect(await screen.findByText(/Verified effect:/)).toBeTruthy();
    expect(screen.getByText(/1\. setMode\(heat\) · DONE · ack applied/)).toBeTruthy();
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();
  });

  it('shows a load error for the proposal list', async () => {
    renderApi(fakeApi({ getProposals: vi.fn(async () => { throw new Error('The API could not be reached. Check the network and the middleware.'); }) }));
    await screen.findByText('Live admin workspace');
    await openPage('Actions');
    expect((await screen.findByRole('alert')).textContent).toMatch(/could not be reached/);
  });
});

describe('Kill switch (API mode)', () => {
  it('asks for confirmation before stopping, and cancel sends nothing', async () => {
    const api = renderApi();
    await screen.findByText('Live admin workspace');
    await openPage('Actions');
    fireEvent.click(await screen.findByRole('button', { name: 'Stop control in salle-01' }));
    const dialog = screen.getByRole('dialog', { name: 'Stop climate control in salle-01?' });
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }));
    expect(api.stopZone).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: 'Stop control in salle-01' }));
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Confirm stop' }));
    expect(await screen.findByText('salle-01: control stopped on the server.')).toBeTruthy();
    expect(api.stopZone).toHaveBeenCalledWith('salle-01');
    expect(screen.getByRole('button', { name: 'Resume control in salle-01' })).toBeTruthy();
  });

  it('shows the error when the zone cannot be stopped', async () => {
    renderApi(fakeApi({ stopZone: vi.fn(async () => { throw new Error('This action requires an administrator account.'); }) }));
    await screen.findByText('Live admin workspace');
    await openPage('Actions');
    fireEvent.click(await screen.findByRole('button', { name: 'Stop control in salle-02' }));
    fireEvent.click(screen.getByRole('button', { name: 'Confirm stop' }));
    expect((await screen.findByRole('alert')).textContent).toBe('This action requires an administrator account.');
  });
});

describe('Thresholds page (API mode)', () => {
  it('validates locally with the CORE rules before saving', async () => {
    const api = renderApi();
    await screen.findByText('Live admin workspace');
    await openPage('Thresholds');
    await screen.findByRole('table', { name: 'Editable thresholds for salle-01' });
    fireEvent.change(screen.getByLabelText('temperature Target'), { target: { value: '25' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save thresholds' }));
    expect((await screen.findByRole('alert')).textContent).toBe('temperature: min < target < max is required.');
    expect(api.saveThresholds).not.toHaveBeenCalled();

    fireEvent.change(screen.getByLabelText('temperature Target'), { target: { value: '20' } });
    fireEvent.click(screen.getByRole('button', { name: 'Add humidity threshold' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save thresholds' }));
    expect(await screen.findByText(/salle-01 thresholds saved on the server/)).toBeTruthy();
    expect(api.saveThresholds).toHaveBeenCalledWith('salle-01', [
      { property: 'temperature', min: 18, max: 24, target: 20, hysteresis: 0.5, maxRatePerHour: 1.5, consecutiveBreaches: 3 },
      { property: 'humidity', min: 40, max: 60, target: 50, hysteresis: 2, maxRatePerHour: 5, consecutiveBreaches: 3 },
    ]);
  });

  it('shows the server rejection (400 INVALID_THRESHOLD)', async () => {
    renderApi(fakeApi({ saveThresholds: vi.fn(async () => { throw Object.assign(new Error('The server rejected the values: temperature : hysteresis trop grande'), { status: 400 }); }) }));
    await screen.findByText('Live admin workspace');
    await openPage('Thresholds');
    await screen.findByRole('table', { name: 'Editable thresholds for salle-01' });
    fireEvent.click(screen.getByRole('button', { name: 'Save thresholds' }));
    expect((await screen.findByRole('alert')).textContent).toMatch(/The server rejected the values/);
  });
});

describe('AI Ops page (API mode)', () => {
  it('shows the LLMOps and HITL metrics as tables', async () => {
    const api = renderApi();
    await screen.findByText('Live admin workspace');
    await openPage('AI Ops');
    expect(await screen.findByText('5400 / 1200')).toBeTruthy();
    expect(screen.getByText('900 / 2400 ms')).toBeTruthy();
    expect(screen.getByRole('table', { name: 'MCP tool calls' }).textContent).toMatch(/getLatestMeasurements9040 ms/);
    expect(screen.getByRole('table', { name: 'HITL decision summary' }).textContent).toMatch(/Approval rate67 %/);
    expect(screen.getByText('Visitors present')).toBeTruthy();
    fireEvent.change(screen.getByLabelText('Metrics period'), { target: { value: '30' } });
    await waitFor(() => expect(api.getAiMetrics).toHaveBeenCalledTimes(2));
    const { from, to } = api.getAiMetrics.mock.calls[1][0];
    expect(Math.round((Date.parse(to) - Date.parse(from)) / 86_400_000)).toBe(30);
  });

  it('shows an error state for a forbidden metrics request', async () => {
    renderApi(fakeApi({ getAiMetrics: vi.fn(async () => { throw new Error('This action requires an administrator account.'); }) }));
    await screen.findByText('Live admin workspace');
    await openPage('AI Ops');
    expect((await screen.findByRole('alert')).textContent).toMatch(/requires an administrator account/);
  });
});

describe('Demo mode', () => {
  it('approves a demo proposal without any server and says so', async () => {
    render(<AdminApp dataSource={createMockDataSource()} />);
    await screen.findByText('Simulated admin workspace');
    expect(await screen.findByLabelText('1 pending')).toBeTruthy();
    const card = await openReview('demo-proposal-01');
    fireEvent.click(within(card).getByRole('button', { name: 'Approve' }));
    expect(await within(card).findByText(/APPROVED in the demo\. Nothing was sent to a server or an actuator\./)).toBeTruthy();
  });

  it('acknowledges a demo alert locally', async () => {
    render(<AdminApp dataSource={createMockDataSource()} />);
    await screen.findByText('Simulated admin workspace');
    await openPage('Alerts');
    fireEvent.click((await screen.findAllByRole('button', { name: 'Acknowledge' }))[0]);
    expect(await screen.findByText(/acknowledged in the demo\. Nothing was sent to a server\./)).toBeTruthy();
  });
});
