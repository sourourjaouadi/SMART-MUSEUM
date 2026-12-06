/*
 * Module  : assistant-panel.component.test
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-04
 * Version : 1.0
 */
import React from 'react';
import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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

  it('creates and continues API conversations, resets to new, and renders source references', async () => {
    const calls = [];
    const listConversations = vi.fn(async () => []);
    const askApi = vi.fn(async (message, options) => {
      calls.push({ message, options });
      return {
        answer: 'Mesures observées\n- 21 °C\nRecommandations\n- Vérifier le capteur.',
        conversationId: 'conv-42',
        mode: 'ollama',
        toolsUsed: ['getLatestMeasurements'],
        sources: ['Guide conservation'],
        sourceReferences: [{
          title: 'Guide conservation',
          reference: 'Source : équipe de conservation',
          text: 'Maintenir une humidité stable.',
          score: 0.9,
        }],
      };
    });
    render(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'jwt' }}
        ask={askApi}
        listConversations={listConversations}
      />,
    );
    await screen.findByText('Aucune conversation enregistrée.');

    ask('Première question');
    expect(await screen.findByText('21 °C')).toBeTruthy();
    expect(screen.getByText(/Sources : Guide conservation/)).toBeTruthy();
    fireEvent.click(screen.getByText('Références des sources (1)'));
    expect(screen.getByText('Source : équipe de conservation')).toBeTruthy();
    expect(screen.getByText('Maintenir une humidité stable.')).toBeTruthy();

    ask('Question de suivi');
    await screen.findByText('Question de suivi');
    expect(calls.map(({ options }) => options)).toEqual([
      { mode: 'api', conversationId: undefined },
      { mode: 'api', conversationId: 'conv-42' },
    ]);
    await waitFor(() => expect(listConversations).toHaveBeenCalledTimes(2));

    fireEvent.click(screen.getByRole('button', { name: 'Nouvelle' }));
    expect(screen.getByRole('heading', { name: 'Nouvelle conversation' })).toBeTruthy();
    expect(screen.queryByText('Première question')).toBeNull();
  });

  it('loads and deletes saved conversations through the API callbacks', async () => {
    const listConversations = vi.fn(async () => [{
      conversationId: 'conv-42',
      createdAt: '2026-12-06T10:00:00Z',
      lastActivity: '2026-12-06T10:04:00Z',
    }]);
    const getConversation = vi.fn(async (conversationId) => ({
      conversationId,
      createdAt: '2026-12-06T10:00:00Z',
      lastActivity: '2026-12-06T10:04:00Z',
      messages: [
        { role: 'user', content: 'Question restaurée' },
        { role: 'assistant', content: 'Réponse restaurée' },
      ],
    }));
    const deleteConversation = vi.fn(async () => {});
    render(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'jwt' }}
        listConversations={listConversations}
        getConversation={getConversation}
        deleteConversation={deleteConversation}
      />,
    );
    const conversation = await screen.findByRole('button', { name: /conv-42 ·/ });
    fireEvent.click(conversation);
    expect(await screen.findByText('Réponse restaurée')).toBeTruthy();
    expect(getConversation).toHaveBeenCalledWith('conv-42', { mode: 'api' });

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer la conversation conv-42' }));
    await waitFor(() => expect(deleteConversation).toHaveBeenCalledWith('conv-42', { mode: 'api' }));
    await waitFor(() => expect(screen.queryByRole('button', {
      name: 'Supprimer la conversation conv-42',
    })).toBeNull());
    expect(screen.getByText('Aucune conversation enregistrée.')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Nouvelle conversation' })).toBeTruthy();
  });

  it('shows safe authentication and network failure messages', async () => {
    const unauthorized = Object.assign(new Error('private backend detail'), { status: 401 });
    const listConversations = vi.fn(async () => { throw unauthorized; });
    const { unmount } = render(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'jwt' }}
        listConversations={listConversations}
      />,
    );
    expect((await screen.findByRole('alert')).textContent).toContain('session a expiré');
    expect(screen.getByRole('alert').textContent).not.toContain('private backend detail');

    unmount();
    render(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'jwt' }}
        listConversations={vi.fn(async () => [])}
        ask={vi.fn(async () => { throw Object.assign(new Error('network down'), { code: 'NETWORK_ERROR' }); })}
      />,
    );
    await screen.findByText('Aucune conversation enregistrée.');
    ask('Question hors ligne');
    expect((await screen.findByRole('alert')).textContent).toContain('Vérifiez la connexion');
    expect(screen.getByRole('alert').textContent).not.toContain('network down');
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
