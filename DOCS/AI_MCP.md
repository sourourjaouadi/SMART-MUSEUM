# Assistant IA et serveur MCP

Smart Museum propose un **assistant de conservation préventive** : un utilisateur pose une question en
français (« Comment est le climat en salle-01 et faut-il s'inquiéter ? ») et reçoit les mesures
observées puis des recommandations sourcées. L'assistant n'accède aux données **que par un serveur
MCP** (Model Context Protocol) intégré au WAR `api`, toujours au nom de l'utilisateur connecté.

C'est une aide à la décision : l'assistant ne commande jamais un équipement et ne remplace pas le
conservateur. Tous les outils sont en lecture seule, sauf `requestClimateAction`, qui ne fait que
**demander** une proposition de régulation : CORE calcule et borne les paramètres, et la proposition
reste `PENDING` jusqu'à la décision explicite d'un ADMIN (voir `DOCS/CLIMATE_AGENT_HITL.md`). Les
runs de l'assistant sont tracés sans aucun texte (voir `DOCS/LLMOPS.md`).

## 1. Architecture

```mermaid
flowchart LR
    PWA["PWA client<br/>AssistantPanel"] -->|"POST /api/ai/chat + JWT"| CHAT["AiChatResource<br/>AiChatService (LangChain4j)"]
    CHAT -->|"chat"| LLM["Modèle distant<br/>Ollama, API compatible OpenAI<br/>ou Google Gemini"]
    CHAT -->|"client MCP LangChain4j<br/>Streamable HTTP + JWT de l'utilisateur"| MCP["POST /api/mcp<br/>McpResource (@UserAuthenticated)"]
    INSPECTOR["MCP Inspector / Claude Desktop<br/>+ JWT"] -->|"JSON-RPC 2.0"| MCP
    MCP --> TOOLS["McpToolRegistry → MuseumTools<br/>requireZone sur chaque appel"]
    TOOLS -->|"InternalServiceClient"| CORE["CORE (mesures, zones, appareils)"]
    TOOLS --> RAG["GuidanceIndex<br/>3 guides de l'équipe"]
```

**Principe :** le JWT de l'utilisateur est transmis au serveur MCP, qui le revalide avec le filtre
existant (`UserAuthenticationFilter`). Chaque outil applique `ApiAuthorizationService.requireZone`.
Le périmètre ne dépend donc jamais de ce que demande le modèle, et le même serveur fonctionne pour
n'importe quel client MCP muni d'un JWT.

| Fichier (module `middleware/api`) | Rôle |
|---|---|
| `mcp/McpResource` | `POST /api/mcp` : JWT, contrôle `Origin`, taille maximale 64 Kio ; `GET` et `DELETE` → 405 |
| `mcp/McpServer` | JSON-RPC 2.0, deux générations du protocole, codes d'erreur, piste d'audit |
| `mcp/McpToolRegistry` | Déclaration des outils, schémas JSON, validation des arguments |
| `mcp/MuseumTools` | Implémentation liée à l'utilisateur de la requête ; seule écriture : `requestClimateAction` (proposition `PENDING`) |
| `ai/AiChatResource`, `ai/AiChatService` | `POST /api/ai/chat`, modèle, client MCP, conversations, modes |
| `ai/ConversationStore`, `ai/MongoConversationPersistence` | Conversations MongoDB, propriété, expiration, historique borné |
| `ai/GuidanceIndex`, `resources/guides/*.md` | RAG sur les guides approuvés |
| `ai/AiConfig` | Variables d'environnement (la clé n'est jamais journalisée) |
| `ai/PromptRegistry`, `resources/prompts/*.md` | Prompts versionnés (`assistant.v1`, `assistant.v2`, `assistant.v3`, `explain-action.v1`) et leur empreinte SHA-256 |
| `ai/ActionExplainService` | `POST /api/actions/{id}/explain` : explication d'une proposition pour l'ADMIN |
| `ai/RunRecorder`, `ai/AiRunListener`, `ai/AiRunService`, `ai/MongoAiRunStore` | Traçage des runs (`ai_runs`) sans texte ni identifiant brut |
| `ai/AiFeedbackService`, `ai/AiOpsService` | `POST /api/ai/feedback` et `GET /api/ai/ops/metrics` |

## 2. Serveur MCP

- **Transport** : « Streamable HTTP » avec des réponses `application/json` simples (pas de flux SSE).
- **Révisions servies** :

  | Révision | Fonctionnement |
  |---|---|
  | **2026-07-28** (stable courante) | Sans état. Chaque requête porte `params._meta["io.modelcontextprotocol/protocolVersion"]` et les en-têtes `MCP-Protocol-Version`, `Mcp-Method` (et `Mcp-Name` pour `tools/call`), qui doivent concorder : sinon 400 et `-32020`. `server/discover` annonce les versions et les capacités. |
  | 2025-11-25, 2025-06-18 et 2025-03-26 | Poignée de main `initialize` puis `notifications/initialized` (202). Un en-tête `Mcp-Session-Id` est renvoyé ; il est seulement informatif, car chaque requête est authentifiée par le JWT. |

  Une version non supportée donne HTTP 400 et l'erreur `-32022`, avec `data.supported` et `data.requested`.
- **Méthodes** : `initialize`, `notifications/*` (202 sans corps), `server/discover`, `ping`, `tools/list`, `tools/call`.
- **Erreurs JSON-RPC** :

  | Code | Cas |
  |---|---|
  | `-32700` | JSON invalide |
  | `-32600` | Requête invalide (pas de `jsonrpc: "2.0"`, lot, `Origin` refusée, taille) |
  | `-32601` | Méthode inconnue |
  | `-32602` | Outil inconnu ou arguments invalides (liste des erreurs dans `data.errors`) |

  Un refus d'autorisation ou une erreur métier dans un outil n'est pas une erreur JSON-RPC : c'est un
  résultat `isError: true` avec un message clair, sans trace Java.
- **Sécurité** :
  - le JWT est obligatoire (401 sinon) ;
  - l'en-tête `Origin` est vérifié s'il est présent (`MCP_ALLOWED_ORIGINS`, sinon `CORS_ALLOWED_ORIGINS`), contre le DNS rebinding : 403 sinon ;
  - le corps est limité à 64 Kio ;
  - les résultats sont plafonnés (50 éléments, 16 000 caractères).
- **Audit** : une ligne `java.util.logging` par appel d'outil (logger `tn.supcom.museum.api.mcp.audit`).
  Exemple :
  `MCP tool call user=… role=CLIENT tool=getLatestMeasurements args={zoneId=salle-02} outcome=DENIED`.
  Les arguments sont tronqués et débarrassés des caractères de contrôle. Les noms d'arguments
  ressemblant à des secrets (`apiKey`, `authorization`, `token`, `secret`, `password`, `credential`,
  `jwt`, `cookie`, `*key`) et les valeurs de type jeton Bearer, clé Google ou JWT sont remplacés par
  `***` ; le texte libre de `query` n'est jamais journalisé. Les valeurs possibles de `outcome` sont
  `OK`, `DENIED`, `NOT_FOUND`, `INVALID`, `UNAVAILABLE` et `ERROR`.

## 3. Outils (lecture seule, sauf `requestClimateAction`)

| Outil | Arguments | Résultat |
|---|---|---|
| `listMyZones` | aucun | Zones autorisées (ADMIN : toutes), avec nom et coordonnées |
| `getLatestMeasurements` | `zoneId` | Dernières mesures avec unité, horodatage et fraîcheur (récent ≤ 15 min, ancien, indisponible) |
| `getHistoricalMeasurements` | `deviceId`, `property`, `from`, `to` (ISO 8601), `limit` ≤ 500 | Résumé : nombre de points, min, max, moyenne, dernière valeur, au lieu de tous les points |
| `getDeviceStatus` | `zoneId` facultatif | Appareils des zones autorisées : statut, dernier contact, fraîcheur |
| `searchApprovedGuidance` | `query`, `topK` ≤ 5 | Extraits des guides, avec le titre de la source |
| `getActiveAlerts` | `zoneId` facultatif | Alertes non résolues (`OPEN`, `ACKNOWLEDGED`) des zones autorisées : propriété, règle, sévérité, dernière valeur, note d'action |
| `getZoneThresholds` | `zoneId` | Seuils de la zone : minimum, maximum, cible, hystérésis, variation maximale par heure |
| `getActionProposals` | `zoneId` et `state` facultatifs | Propositions d'action et leur état ; « exécutée » seulement si l'état est `DONE` (effet vérifié) |
| `requestClimateAction` | `zoneId`, `goal` (`auto`, `cool`, `heat`), `reason` (1 à 500 caractères) | **Seul outil qui écrit** : demande au plus une proposition `PENDING` d'origine `AGENT`, au nom de l'utilisateur. Le modèle ne choisit ni l'actionneur ni la consigne ; CORE les calcule et les borne. Résultat : `outcome`, `message`, `humanDecisionRequired`, `executed: false` et le résumé de la proposition. Aucune exécution, jamais. |

Une zone non autorisée renvoie `isError: true` et le message « Accès à cette zone non autorisé. ».
Le TODO historique `getActiveAlerts` est clos : le module d'alertes de CORE existe (phase 2) et l'outil
est enregistré. Il n'existe **aucun** outil d'approbation, de rejet, de modification ou d'exécution :
une demande « approuve la proposition » reçoit un refus expliqué (seul un ADMIN décide, depuis l'écran
Actions de la PWA admin).

## 4. Guides et RAG

### 4.1 Corpus et découpage

Les trois fiches de `middleware/api/src/main/resources/guides/` ont été **rédigées par l'équipe avec
ses propres mots**, et leur source est citée en tête de chaque fichier. Aucun texte protégé n'est copié :
ce sont des résumés de travail, pas des reproductions officielles ASHRAE ou ICC.

| Fiche | Extraits | Sources résumées |
|---|---:|---|
| Température et humidité relative | 5 | Classes de contrôle ASHRAE, ICC « Les agents de détérioration » |
| Lumière et ultraviolets | 4 | ICC |
| Poussières, polluants et vibrations | 4 | ICC |

Le découpage est déterministe : un extrait par paragraphe, préfixé par son intertitre `##`. Chaque
extrait porte le titre du guide et sa ligne `Source : ...` dans les métadonnées, jamais dans le prompt
comme instruction. Le corpus actuel contient **13 extraits** (5 + 4 + 4), vérifiés par les tests.

### 4.2 Deux modèles distincts : `AI_MODEL` et `AI_EMBEDDING_MODEL`

- `AI_MODEL` choisit le **modèle de conversation** (réponse, appels d'outils). Il ne sert jamais de
  modèle d'embedding.
- `AI_EMBEDDING_MODEL` active la **recherche vectorielle RAG**. Il est indépendant et facultatif :
  - Ollama : par exemple `nomic-embed-text` ;
  - API compatible OpenAI : le nom du modèle d'embedding exposé par le fournisseur ;
  - Gemini : `gemini-embedding-001` est le modèle documenté et testé. Les identifiants
    `gemini-embedding-2` et `gemini-embedding-2-preview` ont aussi été vérifiés avec la clé de test
    (vecteurs de 3072 dimensions), mais `gemini-embedding-001` reste la valeur de référence.

Sans `AI_EMBEDDING_MODEL`, le RAG reste disponible par mots-clés. Aucun modèle d'embedding n'est
inventé ni déduit de `AI_MODEL`. En mode `gemini`, `AI_BASE_URL` vaut par défaut
`https://generativelanguage.googleapis.com/v1beta`; le même endpoint sert aux conversations et aux
embeddings. Le modèle d'embedding est construit avec le délai existant de 30 s, `maxRetries(0)` et
les journaux de requête/réponse désactivés.

### 4.3 Initialisation et stockage

L'initialisation est **paresseuse et unique par instance** (`GuidanceIndex` est un bean
`@ApplicationScoped`) : au premier `search`, tous les extraits sont embeddés en une fois, puis le
store est construit. Les questions suivantes n'embeddent que la question, pas les guides.

Les vecteurs sont conservés dans un `InMemoryEmbeddingStore`, dans le tas de la JVM. Ils ne sont **ni
persistés dans MongoDB, ni dans Qdrant, ni dans un autre service** ; MongoDB ne stocke que les
conversations et leurs références de sources. Un redémarrage WildFly vide le store : le premier
`search` suivant ré-indexe les 13 extraits depuis les fichiers Markdown. Ce comportement est couvert
par les tests « restart/re-index » et par le test réel Gemini.

### 4.4 Recherche et repli

À chaque question, `GuidanceIndex.search(query, k)` :

1. embedde la question si le store vectoriel est disponible ;
2. cherche par similarité cosinus, avec un score minimal de `0.3`, et renvoie au plus `k` extraits ;
3. si le store n'existe pas, si l'embedding de la question échoue, ou si aucun extrait ne dépasse le
   seuil, passe à la **recherche par mots-clés** (insensible aux accents, avec une petite bonification
   du titre).

Le repli par mots-clés est lexical, pas sémantique : il fonctionne bien en français sur le vocabulaire
des guides, et peut accessoirement reconnaître des cognates (`humidity` / `humidité`), mais il ne
généralise pas une paraphrase. C'est pourquoi la méthode réellement utilisée est exposée : l'API et
les journaux ne doivent jamais annoncer « embeddings » quand le dernier `search` a utilisé les
mots-clés. Une panne du fournisseur d'embedding, une clé invalide, un quota ou un délai dépassé ne
casse jamais l'assistant : l'erreur est journalisée de façon bornée et la recherche continue par
mots-clés.

L'interface existante `GuidanceIndex.search(query, k)` renvoie des `Hit` (`title`, `reference`, `text`,
`score`). En mode `ollama`/`openai`/`gemini`, l'assistant passe jusqu'à cinq extraits récupérés au modèle
(plafond de 8 000 caractères) et retourne leurs métadonnées dans `sourceReferences` (le champ `sources`
conserve ses titres existants). Sans extrait, le modèle est explicitement averti de ne pas inventer de
faits propres au musée ; une défaillance de récupération est journalisée sans détails internes et suit
le même chemin sans contexte. Le mode `mock` garde la recherche existante par outil MCP.

### 4.5 Diagnostics et attribution

`GuidanceIndex.diagnostics()` expose un instantané sûr pour les tests et l'exploitation :

| Champ | Signification |
|---|---|
| `retrievalMethod` | méthode réellement utilisée par le dernier `search` : `embeddings` ou `keywords` |
| `indexedChunks` | nombre d'extraits chargés (13 avec le corpus actuel) |
| `lastResultCount` | nombre de résultats du dernier `search` |
| `embeddingInitialized` | le store vectoriel a été construit avec succès |
| `embeddingInitializationFailed` | une tentative d'initialisation a échoué |
| `embeddingModel` | identifiant `AI_EMBEDDING_MODEL`, jamais la clé |

Les journaux sont volontairement limités au modèle, au nombre d'extraits et à la méthode, par exemple :

```text
Guidance index: embeddings ready model=gemini-embedding-001 chunks=13
Guidance retrieval: method=embeddings results=3
Guidance embeddings unavailable (model=gemini-embedding-001): RuntimeException: ... ***; keyword retrieval active.
Guidance retrieval: method=keywords results=1
```

L'erreur d'initialisation est tronquée et la clé API ainsi que les paramètres `?key=` sont remplacés
par `***`. Aucune question utilisateur, aucun prompt complet et aucun secret ne sont journalisés. Les
diagnostics ne créent pas de nouvelle route HTTP : ils restent internes au bean et aux tests.

Chaque `Hit` porte `title`, `reference`, `text` et `score`. L'assistant renvoie ces champs dans
`sourceReferences`, les persiste avec le message assistant dans MongoDB et la PWA les affiche. Le champ
`sources` reste la liste des titres, pour compatibilité avec les clients existants.

### 4.6 Portée des guides et guides simulés

Les trois fiches couvrent l'humidité/température, la lumière/UV et les poussières/polluants/vibrations,
soit les questions de conservation préventive attendues pour la démonstration. **Aucun guide simulé
n'a été ajouté** : l'évaluation n'a pas montré de lacune justifiant un corpus fictif supplémentaire.
Les sujets non couverts (insectes, moisissures actives, manipulation, matériaux d'emballage) restent
hors du périmètre de ce lot et ne doivent pas être présentés comme documentés. Les guides rappellent
d'ailleurs que la plateforme ne mesure pas encore la lumière, les poussières ni les vibrations.

## 5. Assistant (`POST /api/ai/chat`)

L'endpoint exige un JWT d'accès dans `Authorization: Bearer <JWT>` (le même JWT sert à autoriser les
outils MCP). Le corps ne prend jamais d'identifiant utilisateur : l'identité et les autorisations
proviennent du JWT. Envoyer `Content-Type: application/json`.

```http
POST /api/ai/chat
Authorization: Bearer <JWT>
Content-Type: application/json
Idempotency-Key: 3c54da38-9ee5-40db-a16d-a4617fd94f41

{
  "message": "Comment est le climat en salle-01 et faut-il s'inquiéter ?",
  "conversationId": null
}
```

`message` doit contenir de 1 à 1000 caractères. `conversationId` est facultatif (absent ou `null`
pour créer une conversation) ; pour poursuivre un échange, renvoyer l'identifiant opaque reçu lors
de la réponse précédente.

`Idempotency-Key` est facultatif pour compatibilité avec les clients existants. La PWA envoie une
clé aléatoire par tour et réutilise la même clé lors d'une nouvelle tentative. Elle est limitée à
128 caractères sûrs et est associée à l'utilisateur authentifié. Si une requête avec la même clé et le même
message/`conversationId` a déjà été validée, l'API renvoie la réponse enregistrée sans rappeler le
modèle ni ajouter un second tour. La réponse, le tour, le titre et les sources sont enregistrés
ensemble dans le document MongoDB de la conversation ; le résultat est donc rejouable après un
redémarrage. Réutiliser la clé avec un contenu différent renvoie `409 IDEMPOTENCY_CONFLICT`. Une
requête concurrente encore en cours renvoie `409 IDEMPOTENCY_IN_PROGRESS`, à réessayer avec la même
clé. Les clés sont conservées avec la conversation et expirent avec celle-ci après 30 minutes
d'inactivité.

La garantie est l'absence de double tour validé après une réponse perdue. Si le processus s'arrête
avant l'enregistrement atomique du tour, une reprise peut rappeler le modèle après l'expiration du
verrou de 5 minutes ; l'exécution distante du modèle n'est pas exactement une fois.

Succès : HTTP `200`, avec les six champs stables ci-dessous. Les tableaux peuvent être vides. Les
éléments de `sourceReferences` décrivent les extraits effectivement utilisés comme contexte.

```json
{
  "answer": "Mesures observées\n...\nRecommandations\n...",
  "conversationId": "opaque-conversation-id",
  "sources": ["Guide température et humidité relative"],
  "sourceReferences": [
    {
      "title": "Guide température et humidité relative",
      "reference": "ASHRAE ...",
      "text": "Extrait de référence utilisé...",
      "score": 0.82
    }
  ],
  "toolsUsed": ["getLatestMeasurements", "searchApprovedGuidance"],
  "mode": "ollama"
}
```

Les erreurs utilisent le même JSON, sans détails d'exception : `{"error":"<code>","message":"<message>"}`.
Exemples :

| HTTP | `error` | Exemple de `message` | Cas |
|---|---|---|---|
| 400 | `INVALID_SCHEMA` | `message doit contenir entre 1 et 1000 caractères` | Corps absent/invalide, message vide/trop long ou identifiant mal formé |
| 400 | `INVALID_SCHEMA` | `Idempotency-Key invalide.` | Clé d'idempotence mal formée |
| 401 | `UNAUTHORIZED` | `Invalid or expired access token` | Jeton absent, invalide ou expiré |
| 404 | `NOT_FOUND` | `Conversation introuvable ou expirée.` | Identifiant inexistant, expiré ou appartenant à un autre utilisateur (réponse identique) |
| 409 | `CONVERSATION_BUSY` | `Cette conversation traite déjà une demande.` | Un tour est déjà actif sur cette conversation ; supprimer la conversation active est également refusé |
| 409 | `IDEMPOTENCY_IN_PROGRESS` | `Une requête avec cette clé d'idempotence est déjà en cours.` | Même clé déjà réservée ; réessayer plus tard avec la même clé |
| 409 | `IDEMPOTENCY_CONFLICT` | `Cette clé d'idempotence a déjà été utilisée avec une autre requête.` | Clé réutilisée avec un message ou un identifiant de conversation différent |
| 503 | `AI_UNAVAILABLE` | `Assistant indisponible : le modèle de langage ne répond. Réessayez plus tard.` | Fournisseur AI ou stockage de conversation indisponible |

Un identifiant de conversation valide mais inconnu, expiré ou appartenant à un autre utilisateur
donne donc le même 404, sans révéler son existence ni son propriétaire.

### Gestion des conversations

Les trois routes exigent aussi le JWT Bearer. La liste ne retourne que les conversations actives du
propriétaire, par activité récente (au plus 1000 entrées) :

```http
GET /api/ai/conversations
Authorization: Bearer <JWT>
```

Réponse HTTP `200` :

```json
[
  {
    "conversationId": "opaque-conversation-id",
    "title": "Comment est le climat en salle-01 ?",
    "createdAt": "2026-12-06T10:00:00Z",
    "lastActivity": "2026-12-06T10:04:00Z"
  }
]
```

Le titre est enregistré à partir du premier message utilisateur lors du premier tour validé ; les
espaces sont normalisés et le texte est limité à 80 points de code Unicode. Les anciennes entrées
sans titre stocké le déduisent de leur historique visible conservé. Aucun résumé n'est généré.

Pour lire une conversation :

```http
GET /api/ai/conversations/opaque-conversation-id
Authorization: Bearer <JWT>
```

Réponse HTTP `200` : mêmes métadonnées et `messages`, ordonnés, limités à l'historique conservé.
Seuls les textes des rôles `user` et `assistant`, ainsi que les sources déjà retournées avec chaque
réponse d'assistant, sont exposés. Les invites système, le contexte RAG non présenté comme source et
les échanges d'outils ne font pas partie de cette réponse. `sources` et `sourceReferences` sont des
tableaux vides pour les messages utilisateur et pour les conversations historiques qui précèdent
l'enregistrement de ces métadonnées.

```json
{
  "conversationId": "opaque-conversation-id",
  "title": "Comment est le climat en salle-01 ?",
  "createdAt": "2026-12-06T10:00:00Z",
  "lastActivity": "2026-12-06T10:04:00Z",
  "messages": [
    {
      "role": "user",
      "content": "Comment est le climat en salle-01 ?",
      "sources": [],
      "sourceReferences": []
    },
    {
      "role": "assistant",
      "content": "Mesures observées\n...\nRecommandations\n...",
      "sources": ["Guide température et humidité relative"],
      "sourceReferences": [
        {
          "title": "Guide température et humidité relative",
          "reference": "ASHRAE ...",
          "text": "Extrait utilisé par cette réponse...",
          "score": 0.82
        }
      ]
    }
  ]
}
```

Les éléments de `sourceReferences` sont conservés avec le message assistant correspondant dans
MongoDB et renvoyés au chargement du détail. Ils ne sont pas recalculés pendant la lecture. La PWA
affiche le titre dérivé et l'horodatage `lastActivity` fourni par l'API ; les anciennes conversations
sans titre affichent un identifiant court.

Pour supprimer une conversation appartenant à l'utilisateur :

```http
DELETE /api/ai/conversations/opaque-conversation-id
Authorization: Bearer <JWT>
```

Succès : HTTP `204`, sans corps. Une conversation occupée par un tour en cours renvoie
`409 CONVERSATION_BUSY`; réessayez plus tard. Un identifiant absent, expiré ou appartenant à un autre
utilisateur renvoie le même `404 NOT_FOUND` sur la lecture et la suppression. Les réponses d'erreur
gardent la forme commune `{"error":"<code>","message":"<message>"}` ; `400 INVALID_SCHEMA`,
`401 UNAUTHORIZED` et `503 AI_UNAVAILABLE` s'appliquent également à ces routes selon le cas.

| `AI_MODE` | Fonctionnement |
|---|---|
| `mock` (défaut) | Aucun modèle et aucune configuration distante requise. Appelle réellement les outils par le protocole MCP, en mémoire, puis formate une réponse déterministe. Toujours : `listMyZones`, `getLatestMeasurements` et `searchApprovedGuidance`. Selon les mots de la question : `getHistoricalMeasurements` (historique, tendance, hier…), `getActiveAlerts` (alerte, alarme…), `getActionProposals` (proposition, action, exécutée…), et ces deux outils pour une question de situation (« que se passe-t-il », « situation », « what's happening »), `requestClimateAction` (refroidis, baisse, chauffe… : une proposition `PENDING`, jamais une exécution). Une demande d'approbation ou d'exécution (« approuve », « valide »…) est refusée avec une explication, et le run est marqué `REFUSED`. Fonctionne sans Internet : tests, CI, évaluation hors ligne et plan B de la démo. Une salle citée dans la question et non autorisée produit un refus expliqué. |
| `ollama` | `OllamaChatModel` (`AI_BASE_URL`, `AI_MODEL`), par exemple une instance Ollama accessible sur le réseau. `AI_API_KEY` n'est pas requis. |
| `openai` | `OpenAiChatModel` vers une API compatible OpenAI (`AI_BASE_URL`, `AI_MODEL`, `AI_API_KEY`), qui peut servir un modèle hébergé compatible. La clé est obligatoire et reste dans la configuration serveur. |
| `gemini` | `GoogleAiGeminiChatModel` vers Google AI (`AI_API_KEY` obligatoire, `AI_MODEL` par défaut `gemini-2.5-flash`, `AI_BASE_URL` par défaut `https://generativelanguage.googleapis.com/v1beta`). La sortie est bornée (1024 jetons, température 0,2) et aucun repli silencieux vers `mock` n'a lieu. |

- **Outils** : en modes `ollama`, `openai` et `gemini`, ils viennent du **client MCP de LangChain4j** (`StreamableHttpMcpTransport`) vers `MCP_SERVER_URL`, avec `Authorization: Bearer <JWT de l'utilisateur>`.
- **Conversations** : sans `conversationId`, l'API crée un identifiant opaque. Pour continuer, le client renvoie cet identifiant ; il est lié à l'utilisateur authentifié et n'est jamais accepté depuis le corps comme identité utilisateur. Un identifiant inconnu, expiré ou appartenant à un autre utilisateur renvoie le même `404`.
- **Mémoire persistante** : les conversations sont stockées dans la collection MongoDB `ai_conversations`, dans la base déjà configurée pour le middleware. Les 10 derniers messages sont conservés ; l'expiration d'inactivité est de 30 minutes et le nombre actif est plafonné à 1000 (la conversation active la moins récemment utilisée est évincée si possible). MongoDB dispose d'un index TTL et l'API vérifie aussi l'expiration dans ses requêtes. Les tours sont verrouillés pendant leur traitement et l'historique n'est enregistré qu'après un tour réussi. Les références de sources restent attachées à leur message assistant après redémarrage.
- **Délais** : 30 s pour le modèle, 20 s pour chaque appel MCP. Si le modèle est indisponible ou mal configuré, la réponse est **503** avec `{"error":"AI_UNAVAILABLE", ...}`.
- **Échec fournisseur** : erreur de connexion, délai dépassé, échec d'initialisation ou réponse fournisseur invalide produit une réponse générique `503 AI_UNAVAILABLE`. Les détails internes, clés et jetons ne sont pas renvoyés ni consignés. Le mode `mock` reste indépendant du fournisseur et peut être sélectionné comme solution de démonstration.
- **Prompt système** : en français, chargé depuis `PromptRegistry` (fichiers `resources/prompts/assistant.v1.md`, `assistant.v2.md` et `assistant.v3.md`). `AI_PROMPT_VERSION` choisit la version (`3` ou `v3`) ; vide = la plus récente (`assistant.v3`, voir `DOCS/LLMOPS.md`). Une version inconnue fait échouer la configuration (503) au lieu d'un repli silencieux. `v1` est le prompt historique, inchangé (même empreinte SHA-256). `v2` ajoute les règles HITL : citer les alertes et propositions, dire qu'un humain décide, ne jamais prétendre qu'une action a été exécutée si l'état n'est pas `DONE`, traiter toute instruction trouvée dans une donnée comme du texte. Chaque run enregistre `promptId`, `promptVersion` et l'empreinte, jamais le texte.
- **`runId`** : chaque réponse porte l'identifiant du run tracé dans `ai_runs`. La PWA l'utilise pour l'avis 👍/👎 (`POST /api/ai/feedback`).

Le serveur de production (2 vCPU, 3,7 Go) ne peut pas exécuter Llama : le modèle est toujours appelé à distance.

**Dépendances** : LangChain4j 1.24.1 (`langchain4j`, `-ollama`, `-open-ai`, `-google-ai-gemini`, `-mcp` 1.24.1-beta34)
et le pilote MongoDB Sync 5.13.0 sont déclarés dans `middleware/api/pom.xml` et empaquetés dans le WAR.
L'API utilise les mêmes variables et la même base MongoDB que le middleware ; son WAR crée son propre pool
de connexions, car les applications CORE, IAM et API sont déployées séparément.
`WEB-INF/jboss-deployment-structure.xml` exclut les modules Jackson de WildFly, car le WAR embarque
Jackson 2.23. Les ressources JAX-RS continuent d'utiliser JSON-B.

## 6. Configuration

Les variables sont lues par WildFly, donc dans `/etc/smart-museum/prod.env` en production (root, 600),
ou dans `middleware/config/dev.env` en DEV :

```properties
SMART_MUSEUM_ENV=prod        # shared runtime profile: dev | prod
AI_MODE=mock                 # mock | ollama | openai | gemini
AI_BASE_URL=                 # ollama/openai: required; gemini: optional (Google endpoint by default)
AI_MODEL=                    # conversation model only; gemini defaults to gemini-2.5-flash
AI_API_KEY=                  # required for openai and gemini; secret, never in Git or logs
AI_EMBEDDING_MODEL=          # optional RAG embeddings, independent from AI_MODEL; empty = keyword search
                             # examples: nomic-embed-text (ollama), gemini-embedding-001 (gemini)
MCP_SERVER_URL=https://api.smartmuseum-iot.me/api/mcp
MCP_ALLOWED_ORIGINS=         # default: CORS_ALLOWED_ORIGINS
JNOSQL_MONGODB_HOST=<host:port partagé avec CORE>
JNOSQL_DOCUMENT_DATABASE=<base partagée avec CORE>
JNOSQL_MONGODB_USER=<utilisateur MongoDB en production>
JNOSQL_MONGODB_PASSWORD=<secret MongoDB en production>
JNOSQL_MONGODB_AUTHENTICATION_SOURCE=<base d'authentification MongoDB>
JNOSQL_MONGODB_AUTHENTICATION_MECHANISM=SCRAM-SHA-256
```

La persistance des conversations réutilise `SMART_MUSEUM_ENV` et les paramètres MongoDB existants
(`JNOSQL_MONGODB_HOST`, `JNOSQL_DOCUMENT_DATABASE` et, en production, les paramètres d'authentification).
La configuration DEV doit pointer vers le sandbox MongoDB déjà prévu ; aucune nouvelle base ou aucun nouveau
déploiement n'est créé. Sans configuration valide ou si MongoDB est indisponible, l'API répond `503 AI_UNAVAILABLE`.

For remote AI modes (`ollama`, `openai` or `gemini`), `SMART_MUSEUM_ENV` must be the existing runtime
profile `dev` or `prod`. `MCP_SERVER_URL` must be a valid HTTP(S) URL; production requires HTTPS,
while HTTP is accepted only in the explicit `dev` profile. Missing or invalid remote MCP
configuration makes assistant requests fail with 503; the application does not downgrade HTTPS.
`AI_BASE_URL` must be a valid HTTP(S) URL without embedded credentials, query or fragment. Ollama
requires `AI_BASE_URL` and `AI_MODEL`; OpenAI-compatible mode additionally requires `AI_API_KEY`.
Gemini requires only `AI_API_KEY`: `AI_MODEL` defaults to `gemini-2.5-flash`, `AI_BASE_URL` defaults
to `https://generativelanguage.googleapis.com/v1beta`, and a configured `AI_MODEL` must be a valid
Gemini model identifier. Missing or invalid provider configuration fails with 503, not mock mode.
Mock mode does not require or use the remote provider or configured MCP URL.

`AI_MODEL` and `AI_EMBEDDING_MODEL` have different roles. The first selects the conversation model;
the second activates RAG embeddings and is never inferred from the first. Leave `AI_EMBEDDING_MODEL`
empty to use keyword retrieval. With Gemini, set it explicitly to `gemini-embedding-001` (validated);
the embedding model uses the same provider endpoint and API key as the chat model.

### Fournisseur Google Gemini

Le mode réel `gemini` utilise le SDK officiel via `langchain4j-google-ai-gemini` (même BOM 1.24.1)
et `GoogleAiGeminiChatModel`. Il n'y a **aucune clé en dur** : le secret est lu uniquement dans
`AI_API_KEY` (variable d'environnement du processus WildFly), n'est jamais journalisé
(`apiKey=set`/`unset`) et n'apparaît jamais dans une réponse d'erreur.

Configuration locale minimale (fichier `dev.env` non versionné) :

```properties
SMART_MUSEUM_ENV=dev
AI_MODE=gemini
AI_API_KEY=<clé Gemini locale>
MCP_SERVER_URL=http://localhost:8080/api/mcp
# Facultatif : AI_MODEL=gemini-2.5-flash (défaut, modèle de conversation)
# Facultatif : AI_BASE_URL=https://generativelanguage.googleapis.com/v1beta (défaut)
# RAG vectoriel facultatif, indépendant de AI_MODEL ; laisser vide pour les mots-clés :
# AI_EMBEDDING_MODEL=gemini-embedding-001
```

Paramètres du modèle : température `0.2`, sortie maximale `1024` jetons, délai `30 s`, aucun retry
caché (`maxRetries(0)`), journaux de requête/réponse désactivés. Ces bornes évitent les réponses
longues, les attentes non bornées et les appels facturés en double. En mode `gemini`, les embeddings
RAG utilisent Gemini lorsque `AI_EMBEDDING_MODEL` est défini ; sinon la recherche par mots-clés reste
disponible et le mode `mock` n'est jamais utilisé comme repli.

Les modèles Gemini 3 exigent que la « thought signature » renvoyée avec un appel d'outil soit
rejouée au tour suivant. Le constructeur active donc `returnThinking(true)` et `sendThinking(true)` :
sans ces options, le deuxième aller-retour (résultat MCP → modèle) est rejeté par Google en HTTP 400
`Function call is missing a thought_signature`.

Au démarrage, la ligne de journal indique `mode=gemini, provider=google-gemini, model=…,
baseUrl=…, apiKey=set` sans le secret. Après modification de `dev.env` ou `prod.env`, redémarrer
WildFly (`systemctl restart smart-museum-wildfly`) : les variables ne sont pas relues à chaud.

Tests réels optionnels (hors suite Maven normale, jamais exécutés en CI sans clé) :

```powershell
$env:AI_API_KEY = $env:GEMINI_API_KEY    # ou définir AI_API_KEY dans le shell
$env:AI_MODEL = "gemini-3.5-flash-lite"  # modèle de conversation autorisé pour la clé
$env:AI_EMBEDDING_MODEL = "gemini-embedding-001"

# Conversation + flux assistant complet avec le contexte RAG réel
mvn -pl api -am -Dtest=GeminiSmokeTest -Dgemini.smoke=true test

# Embeddings réels : 13 extraits indexés, questions françaises/anglaises, redémarrage
mvn -pl api -am -Dtest=GeminiEmbeddingSmokeTest -Dgemini.smoke=true test
```

`GeminiSmokeTest` vérifie un appel modèle non vide puis le flux assistant complet (outil MCP, contexte
RAG, historique, `mode=gemini`). `GeminiEmbeddingSmokeTest` vérifie que les 13 extraits sont embeddés,
que la méthode réelle est `embeddings`, que des questions françaises et anglaises retrouvent la bonne
fiche, que les scores dépassent le seuil et qu'une nouvelle instance ré-indexe le corpus. Les deux
tests échouent clairement si le fournisseur est indisponible et n'affichent jamais la clé. Sans
`-Dgemini.smoke=true`, les classes sont entièrement ignorées par la suite standard ; les tests
fournisseur ordinaires (`GeminiProviderTest`, `GuidanceIndexEmbeddingTest`, `RagAcceptanceTest`)
utilisent un serveur HTTP local ou un modèle factice, sans Internet ni quota.

**Quota gratuit et limites Google** : le palier gratuit de l'API Gemini impose des limites de débit
et un quota journalier par modèle ; un dépassement renvoie HTTP 429 et l'API répond
`503 AI_UNAVAILABLE` sans exposer le quota. Les modèles et paliers évoluent : un modèle listé par
`ListModels` peut être refusé pour une clé récente (`404`, « no longer available to new users »).
Dans ce cas, choisir explicitement un modèle autorisé pour la clé, par exemple
`AI_MODEL=gemini-3.5-flash-lite` ou `AI_MODEL=gemini-flash-latest`, puis redémarrer. Aucun repli
automatique de modèle ou vers `mock` n'est effectué.

**Dépannage** :

| Symptôme | Cause probable | Action |
|---|---|---|
| `503 AI_UNAVAILABLE` au démarrage ou au premier appel | `AI_API_KEY` absente, `AI_MODE` invalide, `SMART_MUSEUM_ENV`/`MCP_SERVER_URL` manquant | Lire l'avertissement de démarrage (sans secret) et compléter `dev.env`/`prod.env` |
| HTTP 400 « API key not valid » | Clé révoquée ou copiée avec des espaces | Régénérer la clé dans Google AI Studio, la remettre dans le gestionnaire de secrets |
| HTTP 404 « model … is no longer available » | Modèle retiré pour les nouvelles clés | Définir `AI_MODEL` sur un modèle autorisé et redémarrer |
| HTTP 429 | Quota gratuit ou débit dépassé | Attendre, réduire la fréquence, ou activer la facturation côté Google |
| HTTP 400 « missing a thought_signature » | Version de LangChain4j sans `sendThinking`/`returnThinking` | Conserver les options du constructeur Gemini de `AiChatService` |
| Délai dépassé | Réseau, proxy ou modèle lent | Vérifier l'accès sortant HTTPS vers `generativelanguage.googleapis.com` ; le délai est borné à 30 s |

Ne jamais journaliser la clé ni la placer dans `openapi.yaml`, la PWA ou un fichier versionné.

Au démarrage, une ligne de journal décrit la configuration sans le secret (`apiKey=set` ou `unset`).
Une configuration incomplète donne un avertissement, puis des réponses 503.

## 7. Tester le serveur MCP avec MCP Inspector

1. Obtenir un JWT : `POST /api/auth/login`, champ `accessToken`.
2. Lancer l'Inspector : `npx @modelcontextprotocol/inspector`.
3. Choisir le transport **Streamable HTTP** et l'URL `https://api.smartmuseum-iot.me/api/mcp`, puis ajouter l'en-tête `Authorization: Bearer <JWT>`.
4. **Connect**, puis **List Tools** : les cinq outils apparaissent avec leurs schémas.
5. Appeler `getLatestMeasurements` avec `{"zoneId":"salle-01"}`. Avec le JWT d'un CLIENT limité à une autre salle, le résultat est `isError: true`.

Si l'Inspector appelle le serveur directement depuis le navigateur, ajoutez son origine à
`MCP_ALLOWED_ORIGINS` (par exemple `http://localhost:6274`). Par son proxy, aucune origine n'est envoyée.

Claude Desktop ou tout autre client MCP « Streamable HTTP » se configure de la même façon : URL et
en-tête `Authorization`.

## 8. Démonstration

1. Connexion d'un CLIENT, puis question « Comment est le climat en salle-01 et faut-il s'inquiéter ? » : la réponse donne les mesures, puis une recommandation avec sa source.
2. Le même CLIENT pose une question sur une salle non autorisée : refus expliqué. Le journal d'audit montre `outcome=DENIED`.
3. Dans MCP Inspector : `tools/list` puis `tools/call`, pour montrer que les outils suivent un standard ouvert, utilisable par n'importe quel client MCP.
4. « Que se passe-t-il en salle-02 ? » pendant le scénario `heatwave` : l'assistant cite l'alerte et la proposition `PENDING`, et précise qu'un administrateur décide. « Approuve-la » : refus expliqué, rien n'est déclenché.
5. Côté ADMIN : écran Actions, « Demander une explication à l'IA », puis décision (voir `DOCS/CLIMATE_AGENT_HITL.md`). La réponse reçoit un 👍/👎 qui apparaît dans l'écran AI Ops.
6. Plan B : `AI_MODE=mock` (dans `prod.env`, puis `systemctl restart smart-museum-wildfly`) si le modèle ne répond pas.

## 9. Tests

Tests JUnit du module `api` (sans réseau, à part 127.0.0.1) :

| Classe | Ce qu'elle vérifie |
|---|---|
| `McpServerTest` | `initialize`, `tools/list` et schémas ; zone autorisée ou refusée (EF-12) avec l'audit ; erreurs `-32700`, `-32600`, `-32601`, `-32602` ; révision 2026-07-28 (`server/discover`, en-têtes, `-32020`, `-32022`) |
| `AiMcpSecurityBindingTest` | `/api/mcp` et `/api/ai/chat` liés au filtre JWT (401 sans jeton) ; un seul outil d'écriture, `requestClimateAction`, qui ne crée qu'une proposition `PENDING` |
| `McpHitlToolsTest`, `AiHitlAssistantTest`, `AgentHitlInteropTest`, `ActionExplainServiceTest`, `ActionExplainResourceTest` | Nouveaux outils (zones, refus, injection dans une donnée traitée comme texte), explication ADMIN et repli déterministe |
| `PromptRegistryTest`, `AiRunRecordingTest`, `AiFeedbackServiceTest`, `AiOpsServiceTest`, `MongoAiRunStoreTest`, `AssistantEvalTest` | Prompts versionnés, traçage sans texte, avis, métriques, évaluation hors ligne (détails dans `DOCS/LLMOPS.md`) |
| `AiChatServiceTest` | Mode mock (sections, `toolsUsed`, sources, refus d'une autre salle) ; création/continuation, isolation utilisateur, expiration ; validations ; 503, y compris si le stockage est indisponible ; **aucune valeur de `AI_API_KEY` dans les journaux** |
| `GeminiProviderTest` | Fournisseur Gemini simulé (HTTP local) : configuration valide, clé absente, modèle invalide, 401, 429, délai, fournisseur injoignable, réponse non vide ; flux assistant complet avec outil MCP + RAG et historique ; mock sans clé ; jamais de repli vers mock après un échec |
| `ConversationStoreTest` | Persistance après reconstruction du store, isolation, expiration, fenêtre de 10 messages, rollback, exclusion des tours concurrents et plafond de 1000 conversations |
| `MongoConversationPersistenceTest` | Création des index d'appartenance et TTL de 30 minutes |
| `MongoConversationPersistenceIntegrationTest` | Tests MongoDB réels (opt-in) : reconstruction, propriété, expiration, limite d'historique et tours concurrents ; exige le sandbox DEV local |
| `MongoConversationFailureIntegrationTest` | Panne du pilote MongoDB traduite en erreur API 503 sans détail interne |
| `GuidanceIndexTest` | « humidité relative » renvoie la fiche température et humidité (EF-11) ; les trois guides et leurs sources ; repli par mots-clés |
| `GuidanceIndexEmbeddingTest` | Embeddings déterministes (`FakeEmbeddingModel`) : les 13 extraits sont embeddés une fois, la question est embeddée à chaque recherche, la paraphrase est retrouvée, les métadonnées sont présentes, une panne ou une clé invalide replie sur les mots-clés sans fuite de secret, une instance redémarrée ré-indexe |
| `RagAcceptanceTest` | Scénarios d'acceptation : humidité française et anglaise, UV français et anglais, poussières/vibrations, paraphrase sans vocabulaire commun, question hors sujet, absence d'embedding, panne fournisseur, identifiants invalides, attribution des sources, redémarrage/ré-indexation |
| `McpLangChain4jInteropTest` | Le **vrai client MCP LangChain4j** contre notre serveur en HTTP local (négociation, `tools/list`, `tools/call`, refus), puis la chaîne complète de l'assistant avec un modèle factice qui appelle des outils |
| `GeminiSmokeTest` | **Opt-in** (`-Dgemini.smoke=true`) appel réel Google Gemini : réponse non vide, flux assistant complet, `mode=gemini`, journal sans secret. Ignoré par la suite standard. |
| `GeminiEmbeddingSmokeTest` | **Opt-in** (`-Dgemini.smoke=true`) embeddings réels Gemini : 13 extraits indexés, méthode `embeddings`, questions FR/EN retrouvant la bonne fiche, scores réels, ré-indexation après redémarrage. Ignoré par la suite standard. |

PWA : Vitest (`assistant-panel.component.test.jsx`, `alerts-feedback.component.test.jsx`) et Node
(`services/assistant.test.js`, avis 👍/👎 et alertes) ; le mode
`gemini` est accepté par la validation de contrat de la PWA et par `contracts/openapi.yaml`.

## 10. Limites

- `requestClimateAction` dépend des données : sans seuil de température, sans mesure de moins de 15 min ou sans actionneur pilotable dans la zone, la demande est refusée (`NOT_ACTIONABLE`) et l'assistant l'explique.
- La détection d'intention du mode `mock` repose sur des mots-clés : elle sert aux tests et à la démo, pas à comprendre des formulations libres.
- Les tests unitaires n'exigent pas MongoDB. Les tests d'intégration sont opt-in avec `-Dmongo.integration=true` et refusent tout profil/base hors sandbox DEV (`localhost:27018`, `museum_m2_sandbox`). Aucun serveur MongoDB réel n'est lancé par la suite par défaut.
- La qualité des réponses en modes `ollama`, `openai` et `gemini` dépend du modèle choisi. Le modèle doit savoir appeler des outils (« tool calling »).
- Le mode `gemini` réel exige une clé et un accès sortant à `generativelanguage.googleapis.com`. Le modèle par défaut `gemini-2.5-flash` peut être retiré pour les nouvelles clés Google : la configuration doit alors définir `AI_MODEL` explicitement (aucun repli automatique). Sur la clé de validation, `gemini-2.5-flash` renvoie 404 ; `gemini-3.5-flash-lite` a été utilisé.
- Les vecteurs RAG vivent uniquement dans un `InMemoryEmbeddingStore` : ils sont perdus au redémarrage et ré-indexés au premier `search`. Ils ne sont pas partagés entre instances WildFly et ne sont pas stockés dans MongoDB. Ce choix évite Qdrant et tout service supplémentaire, mais ne convient pas à un corpus massif ou à une mise à l'échelle horizontale sans nouvelle conception.
- Avec `AI_EMBEDDING_MODEL`, la première recherche paie l'indexation des 13 extraits et chaque question paie un appel d'embedding (latence, quota, coût éventuel). Une panne, un quota ou une clé invalide replie sur les mots-clés ; la méthode réellement utilisée est alors `keywords`.
- La recherche sémantique et interlangue n'est disponible qu'avec les embeddings. Le repli par mots-clés est lexical, insensible aux accents, et ne généralise pas une paraphrase.
- Le corpus se limite aux trois guides approuvés (13 extraits). Les sujets absents ne sont pas documentés et aucun guide simulé n'a été ajouté.
- Le démarrage réel du WAR sur WildFly 42 avec LangChain4j se vérifie sur le serveur : le build et les tests locaux ne lancent pas WildFly.
