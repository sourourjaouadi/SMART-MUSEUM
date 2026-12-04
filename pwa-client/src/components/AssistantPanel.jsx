/*
 * Module  : AssistantPanel
 * Auteur  : P3 (Frontend), integration P2
 * Date    : 2026-12-04
 * Version : 1.0
 */
import { useState } from 'react';
import { askAssistant as defaultAsk } from '../services/dataSource.js';

const MAX_LENGTH = 1000;
const SECTION_TITLES = ['Mesures observées', 'Recommandations'];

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

function errorMessage(error) {
  if (error?.status === 503) {
    return 'Assistant indisponible : le modèle ne répond pas pour le moment. Réessayez plus tard.';
  }
  if (error?.status === 401) return 'Votre session a expiré. Reconnectez-vous.';
  if (error?.status === 400) return 'La question n’a pas été acceptée (1 à 1000 caractères).';
  return 'La question n’a pas pu être envoyée. Vérifiez la connexion et réessayez.';
}

export default function AssistantPanel({ mode, ask = defaultAsk }) {
  const [question, setQuestion] = useState('');
  const [history, setHistory] = useState([]);
  const [conversationId, setConversationId] = useState();
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState(null);

  async function send(event) {
    event.preventDefault();
    const message = question.trim();
    if (!message || loading) return;
    setLoading(true);
    setError(null);
    setHistory((items) => [...items, { role: 'user', text: message }]);
    setQuestion('');
    try {
      const reply = await ask(message, { mode, conversationId });
      if (reply.conversationId) setConversationId(reply.conversationId);
      setHistory((items) => [...items, { role: 'assistant', ...reply }]);
    } catch (caught) {
      setError(errorMessage(caught));
    } finally {
      setLoading(false);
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

      <ol className="assistant-panel__history" aria-live="polite" aria-label="Conversation">
        {history.map((item, index) => (
          <li key={index} className={`assistant-message assistant-message--${item.role}`}>
            {item.role === 'user' ? (
              <p><strong>Vous :</strong> {item.text}</p>
            ) : (
              <div>
                {splitAnswer(item.answer).map((section, i) => (
                  <div key={i} className="assistant-message__section">
                    {section.title && <h3>{section.title}</h3>}
                    <ul>
                      {section.lines.map((line, j) => <li key={j}>{line}</li>)}
                    </ul>
                  </div>
                ))}
                <p className="assistant-message__meta">
                  {item.toolsUsed.length > 0 && <>Outils utilisés : {item.toolsUsed.join(', ')}</>}
                  {item.sources.length > 0 && <><br />Sources : {item.sources.join(' ; ')}</>}
                  {item.mode === 'mock' && <><br />Mode démonstration</>}
                </p>
              </div>
            )}
          </li>
        ))}
      </ol>

      {loading && <p className="assistant-panel__status" role="status">L’assistant consulte les mesures…</p>}
      {error && <p className="assistant-panel__error" role="alert">{error}</p>}

      <form className="assistant-panel__form" onSubmit={send}>
        <label htmlFor="assistant-question">Votre question</label>
        <textarea
          id="assistant-question"
          value={question}
          maxLength={MAX_LENGTH}
          rows={3}
          placeholder="Exemple : comment est le climat en salle-01 et faut-il s’inquiéter ?"
          onChange={(event) => setQuestion(event.target.value)}
        />
        <div className="assistant-panel__actions">
          <span>{question.length}/{MAX_LENGTH}</span>
          <button type="submit" disabled={loading || question.trim() === ''}>
            {loading ? 'Envoi…' : 'Envoyer'}
          </button>
        </div>
      </form>
    </section>
  );
}
