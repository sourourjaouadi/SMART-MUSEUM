/*
 * Module  : AssistantPanel
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-04
 * Version : 1.0
 */
import { useEffect, useRef, useState } from 'react';
import {
  askAssistant as defaultAsk,
  deleteAssistantConversation as defaultDeleteConversation,
  getAssistantConversation as defaultGetConversation,
  listAssistantConversations as defaultListConversations,
  sendAssistantFeedback as defaultSendFeedback,
} from '../services/dataSource.js';

const MAX_LENGTH = 1000;
const SECTION_TITLES = ['Mesures observées', 'Recommandations'];
/** MCP tool that may create a PENDING proposal: the assistant never executes anything itself. */
const PROPOSAL_TOOL = 'requestClimateAction';

/** Splits an answer into its "Mesures observées" / "Recommandations" blocks; other text stays as notes. */
export function splitAnswer(answer) {
  const sections = [];
  let current = { title: null, lines: [] };
  for (const raw of answer.split('\n')) {
    const line = raw.trim();
    const title = SECTION_TITLES.find((t) => line.replace(/[«»:*#\s]/g, '').startsWith(t.replace(/\s/g, '')));
    if (title && line.length <= title.length + 6) {
      if (current.title || current.lines.length) sections.push(current);
      current = { title, lines: [] };
      continue;
    }
    if (line) current.lines.push(line.replace(/^[-•]\s*/, ''));
  }
  if (current.title || current.lines.length) sections.push(current);
  return sections;
}

function errorMessage(error, context = 'chat') {
  if (error?.status === 404) {
    return 'Cette conversation est introuvable ou a expiré. Actualisez la liste et réessayez.';
  }
  if (error?.status === 409) {
    if (error.backendErrorCode === 'IDEMPOTENCY_CONFLICT')
      return 'Cette clé de requête a déjà été utilisée avec un autre contenu. Envoyez un nouveau message.';
    if (error.backendErrorCode === 'IDEMPOTENCY_IN_PROGRESS')
      return 'Cette requête est toujours en cours. Réessayez dans un instant.';
    return 'Cette conversation traite déjà une demande. Réessayez dans un instant.';
  }
  if (error?.status === 503) {
    return context === 'history'
      ? 'L’historique est temporairement indisponible. Réessayez plus tard.'
      : 'Assistant indisponible : le modèle ne répond pas pour le moment. Réessayez plus tard.';
  }
  if (error?.status === 401) return 'Votre session a expiré. Reconnectez-vous.';
  if (error?.status === 400) return 'La question n’a pas été acceptée (1 à 1000 caractères).';
  return context === 'history'
    ? 'L’historique n’a pas pu être chargé. Vérifiez la connexion et réessayez.'
    : 'La question n’a pas pu être envoyée. Vérifiez la connexion et réessayez.';
}

function restoredMessages(messages) {
  return messages.map((message) =>
    message.role === 'user'
      ? { role: 'user', text: message.content }
      : {
        role: 'assistant',
        answer: message.content,
        toolsUsed: [],
        sources: Array.isArray(message.sources) ? message.sources : [],
        sourceReferences: Array.isArray(message.sourceReferences) ? message.sourceReferences : [],
      },
  );
}

function conversationActivity(value) {
  const date = new Date(value);
  return Number.isFinite(date.getTime()) ? date.toLocaleString() : 'Date inconnue';
}

function conversationTitle(conversation) {
  return conversation.title?.trim() || `Conversation ${conversation.conversationId.slice(0, 8)}`;
}

function isRetryable(error) {
  return (error?.status === 409 && error?.backendErrorCode !== 'IDEMPOTENCY_CONFLICT') ||
    error?.status === 503 ||
    error?.code === 'NETWORK_ERROR' || error?.code === 'TIMEOUT';
}

function newIdempotencyKey() {
  if (globalThis.crypto?.randomUUID) return globalThis.crypto.randomUUID();
  const random = globalThis.crypto?.getRandomValues
    ? [...globalThis.crypto.getRandomValues(new Uint8Array(16))]
        .map((value) => value.toString(16).padStart(2, '0')).join('')
    : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
  return random;
}

export default function AssistantPanel({
  mode,
  session = null,
  ask = defaultAsk,
  listConversations = defaultListConversations,
  getConversation = defaultGetConversation,
  deleteConversation = defaultDeleteConversation,
  sendFeedback = defaultSendFeedback,
}) {
  const [question, setQuestion] = useState('');
  const [history, setHistory] = useState([]);
  const [conversationId, setConversationId] = useState();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);
  const [conversations, setConversations] = useState([]);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [historyError, setHistoryError] = useState(null);
  const [deletingId, setDeletingId] = useState(null);
  const [retryTurn, setRetryTurn] = useState(null);
  const [feedback, setFeedback] = useState({});
  const hasSession = Boolean(session?.accessToken);
  const sessionUserId = session?.user?.userId ?? null;
  const requestContext = `${mode}:${sessionUserId ?? ''}`;
  const requestContextRef = useRef(requestContext);
  const requestGeneration = useRef(0);
  const inFlight = useRef(false);
  const nextTurnId = useRef(0);
  requestContextRef.current = requestContext;
  const [historyOwnerId, setHistoryOwnerId] = useState(sessionUserId);
  const ownsDisplayedHistory = historyOwnerId === sessionUserId;
  const visibleHistory = ownsDisplayedHistory ? history : [];
  const visibleConversations = ownsDisplayedHistory ? conversations : [];
  const visibleConversationId = ownsDisplayedHistory ? conversationId : undefined;
  const visibleQuestion = ownsDisplayedHistory ? question : '';
  const visibleError = ownsDisplayedHistory ? error : null;
  const visibleHistoryError = ownsDisplayedHistory ? historyError : null;
  const visibleLoading = ownsDisplayedHistory ? loading : false;

  useEffect(() => {
    let active = true;
    requestGeneration.current += 1;
    inFlight.current = false;
    setHistoryOwnerId(sessionUserId);
    setHistory([]);
    setConversationId(undefined);
    setConversations([]);
    setQuestion('');
    setLoading(false);
    setRetryTurn(null);
    setError(null);
    setHistoryError(null);
    setDeletingId(null);
    setFeedback({});

    if (mode !== 'api' || !hasSession) {
      setHistoryLoading(false);
      return () => { active = false; };
    }

    setHistoryLoading(true);
    listConversations({ mode })
      .then((items) => {
        if (active) setConversations(items);
      })
      .catch((caught) => {
        if (active) setHistoryError(errorMessage(caught, 'history'));
      })
      .finally(() => {
        if (active) setHistoryLoading(false);
      });

    return () => { active = false; };
  }, [mode, listConversations, hasSession, sessionUserId]);

  async function refreshConversations() {
    if (mode !== 'api' || !hasSession) return;
    const requestContextAtStart = requestContext;
    setHistoryLoading(true);
    setHistoryError(null);
    try {
      const items = await listConversations({ mode });
      if (requestContextRef.current === requestContextAtStart) {
        setConversations(items);
        setHistoryError(null);
      }
    } catch (caught) {
      if (requestContextRef.current === requestContextAtStart)
        setHistoryError(errorMessage(caught, 'history'));
    } finally {
      if (requestContextRef.current === requestContextAtStart) setHistoryLoading(false);
    }
  }

  async function submitQuestion(message, activeConversationId, turnId, idempotencyKey) {
    if (inFlight.current || !ownsDisplayedHistory) return;
    inFlight.current = true;
    const generation = ++requestGeneration.current;
    const requestContextAtStart = requestContext;
    setLoading(true);
    setError(null);
    setHistory((items) => items.map((item) =>
      item.turnId === turnId ? { ...item, failed: false } : item,
    ));
    try {
      const reply = await ask(message, { mode, conversationId: activeConversationId, idempotencyKey });
      if (generation !== requestGeneration.current ||
          requestContextRef.current !== requestContextAtStart) return;
      if (reply.conversationId) setConversationId(reply.conversationId);
      setHistory((items) => items.some((item) => item.role === 'assistant' && item.turnId === turnId)
        ? items
        : [...items, {
          role: 'assistant',
          ...reply,
          turnId,
          toolsUsed: Array.isArray(reply.toolsUsed) ? reply.toolsUsed : [],
          sources: Array.isArray(reply.sources) ? reply.sources : [],
          sourceReferences: Array.isArray(reply.sourceReferences) ? reply.sourceReferences : [],
        }]);
      setRetryTurn(null);
      if (mode === 'api' && !activeConversationId) void refreshConversations();
    } catch (caught) {
      if (generation !== requestGeneration.current ||
          requestContextRef.current !== requestContextAtStart) return;
      setError(errorMessage(caught));
      if (isRetryable(caught)) {
        setHistory((items) => items.map((item) =>
          item.turnId === turnId ? { ...item, failed: true } : item,
        ));
        setRetryTurn({
          message, conversationId: activeConversationId, turnId, idempotencyKey, requestContextAtStart,
        });
      } else {
        setHistory((items) => items.filter((item) => item.turnId !== turnId));
        setQuestion(message);
      }
    } finally {
      if (generation === requestGeneration.current) {
        inFlight.current = false;
        if (requestContextRef.current === requestContextAtStart) setLoading(false);
      }
    }
  }

  function send(event) {
    event.preventDefault();
    const message = visibleQuestion.trim();
    if (!message || visibleLoading || inFlight.current || retryTurn) return;
    const turnId = ++nextTurnId.current;
    const activeConversationId = ownsDisplayedHistory ? conversationId : undefined;
    const idempotencyKey = newIdempotencyKey();
    setHistory((items) => [...items, { role: 'user', text: message, turnId }]);
    setQuestion('');
    void submitQuestion(message, activeConversationId, turnId, idempotencyKey);
  }

  function retryFailedTurn() {
    if (!retryTurn || loading || inFlight.current ||
        retryTurn.requestContextAtStart !== requestContext) return;
    void submitQuestion(
      retryTurn.message, retryTurn.conversationId, retryTurn.turnId, retryTurn.idempotencyKey,
    );
  }

  async function openConversation(id) {
    if (historyLoading || loading) return;
    const requestContextAtStart = requestContext;
    setRetryTurn(null);
    setHistory([]);
    setConversationId(undefined);
    setQuestion('');
    setHistoryLoading(true);
    setHistoryError(null);
    setError(null);
    try {
      const detail = await getConversation(id, { mode });
      if (requestContextRef.current !== requestContextAtStart) return;
      setConversationId(detail.conversationId);
      setHistory(restoredMessages(detail.messages));
      setError(null);
    } catch (caught) {
      if (requestContextRef.current === requestContextAtStart)
        setHistoryError(errorMessage(caught, 'history'));
    } finally {
      if (requestContextRef.current === requestContextAtStart) setHistoryLoading(false);
    }
  }

  function startNewConversation() {
    if (loading || historyLoading) return;
    setConversationId(undefined);
    setHistory([]);
    setRetryTurn(null);
    setQuestion('');
    setError(null);
    setHistoryError(null);
  }

  async function rateAnswer(runId, rating) {
    const current = feedback[runId];
    if (!runId || current?.pending || current?.rating === rating) return;
    const requestContextAtStart = requestContext;
    setFeedback((items) => ({ ...items, [runId]: { rating: current?.rating, pending: true, error: null } }));
    try {
      const receipt = await sendFeedback(runId, rating, { mode });
      if (requestContextRef.current !== requestContextAtStart) return;
      setFeedback((items) => ({ ...items, [runId]: { rating: receipt.rating, pending: false, error: null } }));
    } catch (caught) {
      if (requestContextRef.current !== requestContextAtStart) return;
      const message = caught?.status === 404
        ? 'Cette réponse ne peut plus être évaluée.'
        : caught?.status === 401
          ? 'Votre session a expiré. Reconnectez-vous.'
          : 'Votre avis n’a pas pu être enregistré. Réessayez.';
      setFeedback((items) => ({ ...items, [runId]: { rating: current?.rating, pending: false, error: message } }));
    }
  }

  async function removeConversation(id) {
    if (deletingId || historyLoading || loading) return;
    const requestContextAtStart = requestContext;
    setDeletingId(id);
    setHistoryError(null);
    try {
      await deleteConversation(id, { mode });
      if (requestContextRef.current !== requestContextAtStart) return;
      setConversations((items) => items.filter((item) => item.conversationId !== id));
      if (visibleConversationId === id) {
        setConversationId(undefined);
        setHistory([]);
        setRetryTurn(null);
      }
    } catch (caught) {
      if (requestContextRef.current === requestContextAtStart)
        setHistoryError(errorMessage(caught, 'history'));
    } finally {
      if (requestContextRef.current === requestContextAtStart) setDeletingId(null);
    }
  }

  return (
    <section className="panel assistant-panel" id="assistant" aria-labelledby="assistant-title">
      <div className="panel__heading">
        <div>
          <p className="eyebrow">Aide à la conservation</p>
          <h2 id="assistant-title">Assistant</h2>
        </div>
        <span className="assistant-panel__tag">Lecture seule</span>
      </div>

      <p className="assistant-panel__notice" role="note">
        Aide à la décision — ne remplace pas l’avis du conservateur.
      </p>

      <div className={`assistant-panel__workspace${mode === 'api' ? ' assistant-panel__workspace--with-history' : ''}`}>
        {mode === 'api' && (
          <aside className="assistant-panel__conversations" aria-label="Historique des conversations">
            <div className="assistant-panel__conversation-heading">
              <h3>Conversations</h3>
              <button type="button" onClick={startNewConversation} disabled={visibleLoading || historyLoading}>
                Nouvelle
              </button>
            </div>
            {historyLoading && <p role="status">Chargement de l’historique…</p>}
            {!historyLoading && visibleConversations.length === 0 && (
              <p className="assistant-panel__empty">
                {hasSession
                  ? 'Aucune conversation enregistrée.'
                  : 'Connectez-vous pour consulter vos conversations enregistrées.'}
              </p>
            )}
            {visibleConversations.length > 0 && (
              <ul className="assistant-panel__conversation-list">
                {visibleConversations.map((conversation) => (
                  <li key={conversation.conversationId}>
                    <button
                      type="button"
                      className="assistant-panel__conversation-select"
                      aria-pressed={visibleConversationId === conversation.conversationId}
                      aria-label={`${conversationTitle(conversation)}; dernière activité ${conversation.lastActivity}`}
                      disabled={historyLoading || loading}
                      onClick={() => openConversation(conversation.conversationId)}
                    >
                      {conversationTitle(conversation)} ·{' '}
                      <time dateTime={conversation.lastActivity}>
                        {conversationActivity(conversation.lastActivity)}
                      </time>
                    </button>
                    <button
                      type="button"
                      className="assistant-panel__conversation-delete"
                      aria-label={`Supprimer la conversation ${conversation.conversationId}`}
                      disabled={Boolean(deletingId) || historyLoading || loading}
                      onClick={() => removeConversation(conversation.conversationId)}
                    >
                      {deletingId === conversation.conversationId ? '…' : 'Supprimer'}
                    </button>
                  </li>
                ))}
              </ul>
            )}
            {visibleHistoryError && (
              <div>
                <p className="assistant-panel__error" role="alert">{visibleHistoryError}</p>
                <button
                  type="button"
                  className="assistant-message__retry"
                  onClick={() => void refreshConversations()}
                  disabled={historyLoading}
                >
                  Réessayer l’historique
                </button>
              </div>
            )}
          </aside>
        )}

        <div className="assistant-panel__chat">
          <div className="assistant-panel__chat-heading">
            <h3>{visibleConversationId ? 'Conversation en cours' : 'Nouvelle conversation'}</h3>
            {mode !== 'api' && visibleHistory.length > 0 && (
                <button type="button" onClick={startNewConversation} disabled={visibleLoading || historyLoading}>
                  Nouvelle
                </button>
            )}
          </div>
          {visibleHistory.length === 0 && !historyLoading && (
            <p className="assistant-panel__empty">Posez une question pour commencer la conversation.</p>
          )}
          <ol className="assistant-panel__history" aria-live="polite" aria-label="Conversation">
            {visibleHistory.map((item, index) => (
              <li key={index} className={`assistant-message assistant-message--${item.role}`}>
                {item.role === 'user' ? (
                  <div>
                    <p><strong>Vous :</strong> {item.text}</p>
                    {retryTurn?.turnId === item.turnId && item.failed && (
                      <button
                        type="button"
                        className="assistant-message__retry"
                        onClick={retryFailedTurn}
                        disabled={loading}
                      >
                        Réessayer
                      </button>
                    )}
                  </div>
                ) : (
                  <div>
                    {splitAnswer(typeof item.answer === 'string' ? item.answer : '').map((section, i) => (
                      <div key={i} className="assistant-message__section">
                        {section.title && <h3>{section.title}</h3>}
                        <ul>
                          {section.lines.map((line, j) => <li key={j}>{line}</li>)}
                        </ul>
                      </div>
                    ))}
                    <p className="assistant-message__meta">
                      {item.toolsUsed?.length > 0 && <>Outils utilisés : {item.toolsUsed.join(', ')}</>}
                      {item.sources?.length > 0 && <><br />Sources : {item.sources.join(' ; ')}</>}
                      {item.mode === 'mock' && <><br />Mode démonstration</>}
                    </p>
                    {item.toolsUsed?.includes(PROPOSAL_TOOL) && (
                      <p className="assistant-message__proposal" role="note">
                        Proposition en attente de validation par un administrateur : si une proposition de
                        régulation a été créée, rien n’est exécuté sans décision humaine.
                      </p>
                    )}
                    {item.runId && (
                      <div className="assistant-message__feedback" role="group" aria-label="Avis sur cette réponse">
                        <span>Cette réponse vous a-t-elle aidé ?</span>
                        <button
                          type="button"
                          aria-label="Réponse utile"
                          aria-pressed={feedback[item.runId]?.rating === 'up'}
                          disabled={Boolean(feedback[item.runId]?.pending)}
                          onClick={() => void rateAnswer(item.runId, 'up')}
                        >
                          👍
                        </button>
                        <button
                          type="button"
                          aria-label="Réponse pas utile"
                          aria-pressed={feedback[item.runId]?.rating === 'down'}
                          disabled={Boolean(feedback[item.runId]?.pending)}
                          onClick={() => void rateAnswer(item.runId, 'down')}
                        >
                          👎
                        </button>
                        {feedback[item.runId]?.rating && !feedback[item.runId]?.error && (
                          <span role="status">Merci pour votre avis.</span>
                        )}
                        {feedback[item.runId]?.error && (
                          <span className="assistant-panel__error" role="alert">{feedback[item.runId].error}</span>
                        )}
                      </div>
                    )}
                    {item.sourceReferences?.length > 0 && (
                      <details className="assistant-message__references">
                        <summary>Références des sources ({item.sourceReferences.length})</summary>
                        <ul>
                          {item.sourceReferences.map((source, sourceIndex) => (
                            <li key={`${source.reference}-${sourceIndex}`}>
                              <strong>{source.title}</strong>
                              <p>{source.reference}</p>
                              {source.text && <p>{source.text}</p>}
                              {Number.isFinite(source.score) && <small>Score : {source.score}</small>}
                            </li>
                          ))}
                        </ul>
                      </details>
                    )}
                  </div>
                )}
              </li>
            ))}
          </ol>

          {visibleLoading && <p className="assistant-panel__status" role="status">L’assistant consulte les mesures…</p>}
          {visibleError && <p className="assistant-panel__error" role="alert">{visibleError}</p>}

          <form className="assistant-panel__form" onSubmit={send}>
            <label htmlFor="assistant-question">Votre question</label>
            <textarea
              id="assistant-question"
              value={visibleQuestion}
              maxLength={MAX_LENGTH}
              rows={3}
              placeholder="Exemple : comment est le climat en salle-01 et faut-il s’inquiéter ?"
              onChange={(event) => setQuestion(event.target.value)}
            />
            <div className="assistant-panel__actions">
              <span>{visibleQuestion.length}/{MAX_LENGTH}</span>
              <button
                type="submit"
                disabled={visibleLoading || Boolean(retryTurn) || visibleQuestion.trim() === ''}
              >
                {visibleLoading ? 'Envoi…' : 'Envoyer'}
              </button>
            </div>
          </form>
        </div>
      </div>
    </section>
  );
}
