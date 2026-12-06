/*
 * Module  : assistant-panel.component.test
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-04
 * Version : 1.0
 */
import React from 'react';
import { act, cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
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
    expect(calls[0].mode).toBe('api');
    expect(calls[0].conversationId).toBeUndefined();
    expect(calls[0].idempotencyKey).toMatch(/^[A-Za-z0-9._:-]{1,128}$/);
    expect(calls[1].mode).toBe('api');
    expect(calls[1].conversationId).toBe('conv-42');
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
    expect(calls.map(({ options }) => options.conversationId)).toEqual([undefined, 'conv-42']);
    expect(calls[0].options.idempotencyKey).not.toBe(calls[1].options.idempotencyKey);
    await waitFor(() => expect(listConversations).toHaveBeenCalledTimes(2));

    fireEvent.click(screen.getByRole('button', { name: 'Nouvelle' }));
    expect(screen.getByRole('heading', { name: 'Nouvelle conversation' })).toBeTruthy();
    expect(screen.queryByText('Première question')).toBeNull();
  });

  it('loads and deletes saved conversations through the API callbacks', async () => {
    const listConversations = vi.fn(async () => [{
      conversationId: 'conv-42',
      title: 'Question sur la température',
      createdAt: '2026-12-06T10:00:00Z',
      lastActivity: '2026-12-06T10:04:00Z',
    }]);
    const getConversation = vi.fn(async (conversationId) => ({
      conversationId,
      createdAt: '2026-12-06T10:00:00Z',
      lastActivity: '2026-12-06T10:04:00Z',
      messages: [
        { role: 'user', content: 'Question restaurée' },
        {
          role: 'assistant',
          content: 'Réponse restaurée',
          sources: ['Guide restauré'],
          sourceReferences: [{
            title: 'Guide restauré',
            reference: 'DOC-RESTORED',
            text: 'Extrait sauvegardé.',
            score: 0.8,
          }],
        },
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
    const conversation = await screen.findByRole('button', { name: /Question sur la température;/ });
    fireEvent.click(conversation);
    expect(await screen.findByText('Réponse restaurée')).toBeTruthy();
    fireEvent.click(screen.getByText('Références des sources (1)'));
    expect(screen.getByText('Extrait sauvegardé.')).toBeTruthy();
    expect(getConversation).toHaveBeenCalledWith('conv-42', { mode: 'api' });

    fireEvent.click(screen.getByRole('button', { name: 'Supprimer la conversation conv-42' }));
    await waitFor(() => expect(deleteConversation).toHaveBeenCalledWith('conv-42', { mode: 'api' }));
    await waitFor(() => expect(screen.queryByRole('button', {
      name: 'Supprimer la conversation conv-42',
    })).toBeNull());
    expect(screen.getByText('Aucune conversation enregistrée.')).toBeTruthy();
    expect(screen.getByRole('heading', { name: 'Nouvelle conversation' })).toBeTruthy();
  });

  it('hides the previous user history immediately and ignores its pending conversation response', async () => {
    let resolveUserBConversations;
    let resolveUserAConversation;
    const userBConversations = new Promise((resolve) => {
      resolveUserBConversations = resolve;
    });
    const userAConversation = new Promise((resolve) => {
      resolveUserAConversation = resolve;
    });
    const listConversations = vi.fn()
      .mockResolvedValueOnce([{
        conversationId: 'user-a-conv',
        createdAt: '2026-12-06T10:00:00Z',
        lastActivity: '2026-12-06T10:04:00Z',
      }])
      .mockReturnValueOnce(userBConversations);
    const getConversation = vi.fn(() => userAConversation);
    const { rerender } = render(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'user-a-token', user: { userId: 'user-a' } }}
        listConversations={listConversations}
        getConversation={getConversation}
      />,
    );

    fireEvent.click(await screen.findByText(/^Conversation user-a-c ·/));
    await waitFor(() => expect(getConversation).toHaveBeenCalledWith('user-a-conv', { mode: 'api' }));

    rerender(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'user-b-token', user: { userId: 'user-b' } }}
        listConversations={listConversations}
        getConversation={getConversation}
      />,
    );
    expect(screen.queryByText(/^Conversation user-a-c ·/)).toBeNull();
    expect(screen.queryByText('Conversation privée de A')).toBeNull();

    await act(async () => {
      resolveUserAConversation({
        conversationId: 'user-a-conv',
        messages: [{ role: 'assistant', content: 'Conversation privée de A' }],
      });
      await userAConversation;
    });
    expect(screen.queryByText('Conversation privée de A')).toBeNull();

    await act(async () => {
      resolveUserBConversations([{
        conversationId: 'user-b-conv',
        createdAt: '2026-12-06T10:00:00Z',
        lastActivity: '2026-12-06T10:04:00Z',
      }]);
      await userBConversations;
    });
    expect(await screen.findByText(/^Conversation user-b-c ·/)).toBeTruthy();
    expect(screen.queryByText(/^Conversation user-a-c ·/)).toBeNull();
  });

  it('ignores a pending assistant reply after account switch and starts without the old conversation id', async () => {
    let resolveUserAReply;
    const userAReply = new Promise((resolve) => {
      resolveUserAReply = resolve;
    });
    const askApi = vi.fn()
      .mockReturnValueOnce(userAReply)
      .mockResolvedValueOnce({
        answer: 'Réponse de B',
        conversationId: 'user-b-conv',
        mode: 'ollama',
        toolsUsed: [],
        sources: [],
        sourceReferences: [],
      });
    const props = {
      mode: 'api',
      listConversations: vi.fn(async () => []),
      ask: askApi,
    };
    const { rerender } = render(
      <AssistantPanel
        {...props}
        session={{ accessToken: 'user-a-token', user: { userId: 'user-a' } }}
      />,
    );
    await screen.findByText('Aucune conversation enregistrée.');
    ask('Question privée de A');
    expect(await screen.findByText(/Question privée de A/)).toBeTruthy();

    rerender(
      <AssistantPanel
        {...props}
        session={{ accessToken: 'user-b-token', user: { userId: 'user-b' } }}
      />,
    );
    expect(screen.queryByText(/Question privée de A/)).toBeNull();
    await screen.findByText('Aucune conversation enregistrée.');

    await act(async () => {
      resolveUserAReply({
        answer: 'Réponse privée de A',
        conversationId: 'user-a-conv',
        mode: 'ollama',
        toolsUsed: [],
        sources: [],
        sourceReferences: [],
      });
      await userAReply;
    });
    expect(screen.queryByText(/Réponse privée de A/)).toBeNull();
    expect(screen.queryByText(/Question privée de A/)).toBeNull();

    ask('Question de B');
    expect(await screen.findByText('Réponse de B')).toBeTruthy();
    expect(askApi.mock.calls[1][1].mode).toBe('api');
    expect(askApi.mock.calls[1][1].conversationId).toBeUndefined();
    expect(askApi.mock.calls[1][1].idempotencyKey).toBeTruthy();
  });

  it('retries a recoverable failed turn without duplicating its user message or later submissions', async () => {
    let resolveRetry;
    const retryResponse = new Promise((resolve) => {
      resolveRetry = resolve;
    });
    const askApi = vi.fn()
      .mockRejectedValueOnce(Object.assign(new Error('temporary provider failure'), { status: 503 }))
      .mockReturnValueOnce(retryResponse);
    render(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'jwt', user: { userId: 'user-a' } }}
        ask={askApi}
        listConversations={vi.fn(async () => [])}
      />,
    );
    await screen.findByText('Aucune conversation enregistrée.');

    ask('Question à réessayer');
    expect(await screen.findByRole('button', { name: 'Réessayer' })).toBeTruthy();
    fireEvent.click(screen.getByRole('button', { name: 'Réessayer' }));
    fireEvent.submit(screen.getByLabelText('Votre question').closest('form'));
    expect(askApi).toHaveBeenCalledTimes(2);
    expect(askApi.mock.calls[1][1].idempotencyKey).toBe(askApi.mock.calls[0][1].idempotencyKey);
    expect(askApi.mock.calls[1][1].conversationId).toBe(askApi.mock.calls[0][1].conversationId);
    expect(screen.getAllByText(/Question à réessayer/)).toHaveLength(1);

    await act(async () => {
      resolveRetry({
        answer: 'Réponse récupérée',
        conversationId: 'conv-retry',
        mode: 'ollama',
        toolsUsed: [],
        sources: [],
        sourceReferences: [],
      });
      await retryResponse;
    });
    expect(await screen.findByText('Réponse récupérée')).toBeTruthy();
    expect(screen.getAllByText(/Question à réessayer/)).toHaveLength(1);
    expect(screen.queryByRole('button', { name: 'Réessayer' })).toBeNull();
  });

  it('does not offer a futile retry when the backend rejects a reused key with changed content', async () => {
    const askApi = vi.fn().mockRejectedValue(Object.assign(new Error('conflicting payload'), {
      status: 409,
      backendErrorCode: 'IDEMPOTENCY_CONFLICT',
    }));
    render(
      <AssistantPanel
        mode="api"
        session={{ accessToken: 'jwt', user: { userId: 'user-a' } }}
        ask={askApi}
        listConversations={vi.fn(async () => [])}
      />,
    );
    ask('Question à corriger');

    expect((await screen.findByRole('alert')).textContent).toMatch(/nouveau message/i);
    expect(screen.queryByRole('button', { name: 'Réessayer' })).toBeNull();
    expect(screen.getByLabelText('Votre question').value).toBe('Question à corriger');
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
