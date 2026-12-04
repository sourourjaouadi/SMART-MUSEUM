/*
 * Module  : assistant-panel.component.test
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-04
 * Version : 1.0
 */
import React from 'react';
import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import AssistantPanel, { splitAnswer } from './AssistantPanel.jsx';
import { askAssistant, MOCK_ASSISTANT_ANSWER } from '../services/dataSource.js';

afterEach(cleanup);

function ask(text) {
  fireEvent.change(screen.getByLabelText('Votre question'), { target: { value: text } });
  fireEvent.click(screen.getByRole('button', { name: 'Envoyer' }));
}

describe('AssistantPanel', () => {
  it('renders the decision-support notice and an empty form', () => {
    render(<AssistantPanel mode="mock" />);
    expect(screen.getByRole('heading', { name: 'Assistant' })).toBeTruthy();
    expect(screen.getByText('Aide à la décision — ne remplace pas l’avis du conservateur.')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Envoyer' }).disabled).toBe(true);
  });

  it('sends a question in demo mode and shows measurements, recommendations, tools and sources', async () => {
    render(<AssistantPanel mode="mock" ask={askAssistant} />);
    ask('Comment est le climat en salle-01 ?');

    expect(await screen.findByRole('heading', { name: 'Mesures observées' })).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Recommandations' })).toBeTruthy();
    expect(screen.getByText('Vous :')).toBeTruthy();
    expect(screen.getByText(/Outils utilisés : listMyZones, getLatestMeasurements, searchApprovedGuidance/)).toBeTruthy();
    expect(screen.getByText(/Sources : Guide température et humidité relative/)).toBeTruthy();
    expect(screen.getByText(/Mode démonstration$/)).toBeTruthy();
  });

  it('keeps the conversation id and shows a clear message when the assistant is unavailable (503)', async () => {
    const calls = [];
    const fake = vi.fn(async (message, options) => {
      calls.push(options);
      if (calls.length === 2) throw Object.assign(new Error('HTTP 503'), { status: 503 });
      return { ...MOCK_ASSISTANT_ANSWER, conversationId: 'conv-42' };
    });
    render(<AssistantPanel mode="api" ask={fake} />);
    ask('Première question');
    await screen.findByRole('heading', { name: 'Mesures observées' });
    ask('Deuxième question');

    expect((await screen.findByRole('alert')).textContent).toMatch(/^Assistant indisponible/);
    expect(calls[0]).toEqual({ mode: 'api', conversationId: undefined });
    expect(calls[1]).toEqual({ mode: 'api', conversationId: 'conv-42' });
  });
});

describe('splitAnswer', () => {
  it('separates observed measurements from recommendations', () => {
    const sections = splitAnswer('Mesures observées\n- 21 °C\n\n**Recommandations :**\n- Stabiliser\nNote finale');
    expect(sections.map((s) => s.title)).toEqual(['Mesures observées', 'Recommandations']);
    expect(sections[0].lines).toEqual(['21 °C']);
    expect(sections[1].lines).toEqual(['Stabiliser', 'Note finale']);
  });
});
