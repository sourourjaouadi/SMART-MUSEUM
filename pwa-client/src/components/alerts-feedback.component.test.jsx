/*
 * Module  : alerts-feedback.component.test
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-14
 * Version : 1.0
 */
import React from 'react';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AlertsPanel from './AlertsPanel.jsx';
import AssistantPanel from './AssistantPanel.jsx';
import { askAssistant, getAlerts, MOCK_ASSISTANT_ANSWER } from '../services/dataSource.js';

afterEach(cleanup);

const session = { accessToken: 'jwt', user: { userId: 'u1', zoneIds: ['salle-01'] } };

function ask(text) {
  fireEvent.change(screen.getByLabelText('Votre question'), { target: { value: text } });
  fireEvent.click(screen.getByRole('button', { name: 'Envoyer' }));
}

describe('AlertsPanel', () => {
  it('shows the demo alert of the selected zone in mock mode', async () => {
    render(<AlertsPanel zoneId="salle-01" mode="mock" getAlerts={getAlerts} />);
    expect(await screen.findByText(/Avertissement · Humidité relative/)).toBeTruthy();
    expect(screen.getByText('1 ouverte')).toBeTruthy();
  });

  it('shows an empty state when the zone has no current alert', async () => {
    render(<AlertsPanel zoneId="salle-02" mode="mock" getAlerts={getAlerts} />);
    expect(await screen.findByText('Aucune alerte en cours')).toBeTruthy();
  });

  it('loads the zone alerts in API mode, and hides resolved ones', async () => {
    const fetchAlerts = vi.fn(async () => [
      { alertId: 'a1', zoneId: 'salle-01', property: 'temperature', severity: 'CRITICAL', state: 'ACKNOWLEDGED',
        message: 'Température trop élevée', openedAt: '2026-12-14T08:00:00Z', lastValue: 26.1, unit: '°C' },
      { alertId: 'a2', zoneId: 'salle-01', property: 'humidity', severity: 'WARNING', state: 'RESOLVED',
        openedAt: '2026-12-13T08:00:00Z' },
    ]);
    render(<AlertsPanel zoneId="salle-01" mode="api" session={session} getAlerts={fetchAlerts} />);
    expect(await screen.findByText(/Critique · Température/)).toBeTruthy();
    expect(screen.getByText(/Prise en compte/)).toBeTruthy();
    expect(screen.queryByText(/Avertissement · Humidité/)).toBeNull();
    expect(fetchAlerts).toHaveBeenCalledWith('salle-01', { mode: 'api' });
  });

  it('shows the alerts of every zone of the user when no zone is given', async () => {
    const fetchAlerts = vi.fn(async () => [
      { alertId: 'a1', zoneId: 'salle-01', property: 'humidity', severity: 'WARNING', state: 'OPEN' },
      { alertId: 'a2', zoneId: 'salle-02', property: 'temperature', severity: 'CRITICAL', state: 'OPEN' },
    ]);
    render(<AlertsPanel mode="api" session={session} getAlerts={fetchAlerts} />);
    expect(await screen.findByText(/Avertissement · Humidité relative · salle-01/)).toBeTruthy();
    expect(screen.getByText(/Critique · Température · salle-02/)).toBeTruthy();
    expect(screen.getByText('2 ouvertes')).toBeTruthy();
    expect(fetchAlerts).toHaveBeenCalledWith(undefined, { mode: 'api' });
  });

  it('does not call the API without a session and explains why', () => {
    const fetchAlerts = vi.fn();
    render(<AlertsPanel zoneId="salle-01" mode="api" getAlerts={fetchAlerts} />);
    expect(screen.getByText('Connectez-vous pour voir les alertes de vos zones.')).toBeTruthy();
    expect(fetchAlerts).not.toHaveBeenCalled();
  });

  it('shows an error state when the alert feed fails', async () => {
    const fetchAlerts = vi.fn(async () => { throw Object.assign(new Error('HTTP 403'), { status: 403 }); });
    render(<AlertsPanel zoneId="salle-09" mode="api" session={session} getAlerts={fetchAlerts} />);
    expect((await screen.findByRole('alert')).textContent).toBe('Cette zone ne vous est pas attribuée.');
  });
});

describe('AssistantPanel feedback and proposals', () => {
  it('sends a thumbs-up with the run id only and confirms it', async () => {
    const sendFeedback = vi.fn(async (runId, rating) => ({ runId, rating, updatedAt: '2026-12-14T10:00:00Z' }));
    const fake = vi.fn(async () => ({ ...MOCK_ASSISTANT_ANSWER, mode: 'gemini', runId: 'run-123', conversationId: 'c1' }));
    render(<AssistantPanel mode="api" ask={fake} sendFeedback={sendFeedback} listConversations={async () => []} />);
    ask('Climat en salle-01 ?');
    fireEvent.click(await screen.findByRole('button', { name: 'Réponse utile' }));
    expect(await screen.findByText('Merci pour votre avis.')).toBeTruthy();
    expect(sendFeedback).toHaveBeenCalledWith('run-123', 'up', { mode: 'api' });
    expect(screen.getByRole('button', { name: 'Réponse utile' }).getAttribute('aria-pressed')).toBe('true');
  });

  it('shows a clear error when feedback cannot be saved and lets the user retry', async () => {
    const sendFeedback = vi.fn()
      .mockRejectedValueOnce(Object.assign(new Error('HTTP 503'), { status: 503 }))
      .mockResolvedValueOnce({ runId: 'run-9', rating: 'down', updatedAt: 'now' });
    const fake = vi.fn(async () => ({ ...MOCK_ASSISTANT_ANSWER, runId: 'run-9', conversationId: 'c1' }));
    render(<AssistantPanel mode="mock" ask={fake} sendFeedback={sendFeedback} />);
    ask('Question');
    fireEvent.click(await screen.findByRole('button', { name: 'Réponse pas utile' }));
    expect((await screen.findByRole('alert')).textContent).toBe('Votre avis n’a pas pu être enregistré. Réessayez.');
    fireEvent.click(screen.getByRole('button', { name: 'Réponse pas utile' }));
    await waitFor(() => expect(screen.getByText('Merci pour votre avis.')).toBeTruthy());
    expect(sendFeedback).toHaveBeenCalledTimes(2);
  });

  it('offers no feedback buttons when the answer has no run id', async () => {
    const { runId, ...withoutRun } = MOCK_ASSISTANT_ANSWER;
    const fake = vi.fn(async () => ({ ...withoutRun, conversationId: 'c1' }));
    render(<AssistantPanel mode="mock" ask={fake} />);
    ask('Question');
    await screen.findByRole('heading', { name: 'Mesures observées' });
    expect(runId).toBe('demo-run');
    expect(screen.queryByRole('button', { name: 'Réponse utile' })).toBeNull();
  });

  it('tells the user that a requested proposal waits for an administrator', async () => {
    const fake = vi.fn(async () => ({
      ...MOCK_ASSISTANT_ANSWER,
      toolsUsed: ['listMyZones', 'requestClimateAction'],
      conversationId: 'c1',
    }));
    render(<AssistantPanel mode="mock" ask={fake} />);
    ask('Peux-tu refroidir la salle-01 ?');
    expect(await screen.findByText(/Proposition en attente de validation par un administrateur/)).toBeTruthy();
  });

  it('shows no proposal notice for a plain question in demo mode', async () => {
    render(<AssistantPanel mode="mock" ask={askAssistant} />);
    ask('Comment est le climat ?');
    await screen.findByRole('heading', { name: 'Mesures observées' });
    expect(screen.queryByText(/Proposition en attente de validation/)).toBeNull();
  });
});
