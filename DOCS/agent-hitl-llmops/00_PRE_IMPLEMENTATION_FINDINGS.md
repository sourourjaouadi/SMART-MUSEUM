# Agent de climat, validation humaine (HITL) et LLMOps — Phase 0 : constats avant implémentation

| Élément | Valeur |
|---|---|
| Date | 2026-12-13 |
| Branche | `feature/climate-agent-hitl-llmops`, créée depuis `main` |
| Commit de départ | `6df6054` (« Merge pull request #27 … JSON-B garde comme fournisseur JSON ») |
| Responsable | P2 (middleware, API, IA, DevOps) |

## 1. État du dépôt au départ

- `main` local identique à `origin/main` (`6df6054`), aucun fichier suivi modifié.
- Un fichier non suivi, conservé tel quel et hors de ce travail : `DOCS/JOURNAL_2026-12-04.md`.

## 2. Baseline des tests (exécutée, pas seulement lue)

| Suite | Commande | Résultat |
|---|---|---|
| Middleware CORE | `mvn -B -f middleware/pom.xml clean verify` | 55 tests, 0 échec |
| Middleware IAM | (même commande) | 16 tests, 0 échec |
| Middleware API | (même commande) | 136 tests : 124 réussis, 12 ignorés, 0 échec |
| Build | (même commande) | BUILD SUCCESS, 3 WAR produits |
| PWA client | `npm test` | Node 52/52, Vitest 25/25 |
| PWA admin | `npm test` | Node 17/17, Vitest 45/45 |
| Node-RED | `node --test test/flows.test.mjs` | 31/31 |
| Passerelle | `python -m pytest -q` (Python 3.11, venv) | 39/39 |

Les 12 tests API ignorés le sont par conception :
- 3 tests « smoke » Gemini qui demandent une vraie clé (`GeminiSmokeTest`, `GeminiEmbeddingSmokeTest`) ;
- 9 tests d'intégration MongoDB activés par `-Dmongo.integration=true` (`MongoConversationPersistenceIntegrationTest`, `MongoConversationFailureIntegrationTest`).

**Différences avec les chiffres du cahier des charges** (le code fait foi) :

| Suite | Cahier des charges | Mesuré |
|---|---|---|
| Passerelle | 27 tests | 39 |
| Node-RED | 18 tests | 31 |

**Remarque sur l'environnement :**
- Le Python par défaut du poste est une version alpha (3.15.0a2), incompatible avec pytest. Les tests de la passerelle tournent avec Python 3.11 dans un environnement virtuel temporaire.
- Le CI utilise ses propres versions.

## 3. Faits vérifiés dans le code

### 3.1 Ingestion et validation (CORE)
- Le chemin d'ingestion est `InternalCoreResource.ingest` → `ValidationChain.process` → `Outcome.ACCEPTED | DUPLICATE`.
- Les erreurs sont levées comme `ApiException` (400, 403, 422).
- `PersistHandler` est le dernier maillon. Le moniteur de climat doit donc être appelé **après** `validation.process`, et **seulement** pour `ACCEPTED`, dans `InternalCoreResource.ingest`.
- `RangeHandler` fixe les plages physiques : température −40 à 85 °C, humidité 0 à 100 %.
- `MeasurementData` n'a pas de requête « par zone et propriété ». Une méthode dérivée sera ajoutée (`findByZoneIdAndPropertyAndObservedAtBetweenOrderByObservedAtDesc`), même convention de nommage que les requêtes existantes.

### 3.2 WoT et découverte
- `ThingDescriptionValidator` **accepte déjà** la section `actions` (`AFFORDANCE_TYPES = properties, actions, events`), mais ne contrôle ni le schéma `input` ni ses bornes.
  - Ajout prévu : une fonction `declaredActions(td)` qui extrait chaque action et les bornes de son `input`, pour vérifier les commandes. Aucun contrôle existant n'est affaibli.
- `ThingEntity` ne stocke que les propriétés déclarées. Les bornes des actions seront relues depuis la TD JSON stockée (`ThingRepository.findJson`), sans changer le schéma de la collection `things`.
- La découverte d'un actionneur suit le flux existant : `announce` met l'appareil en `pending`, puis `approve` (ADMIN) le passe en `active`. Aucun changement n'est nécessaire.

### 3.3 Persistance et atomicité
- CORE utilise Jakarta Data / JNoSQL 1.1.20 (`BasicRepository`, requêtes dérivées, `@Insert`).
- Le WAR CORE embarque déjà `mongodb-driver-sync-5.13.0` (dépendance transitive de `jnosql-mongodb`).
- L'API utilise déjà ce pilote directement pour les opérations atomiques (`MongoConversationPersistence` : `findOneAndUpdate`, index unique partiel, verrous à bail).
- Jakarta Data 1.0 n'offre pas de mise à jour conditionnelle qui renvoie le nombre de documents modifiés pour un filtre sur l'état. Je n'ai pas pu vérifier que JNoSQL 1.1.20 le permet de façon fiable pour MongoDB.

### 3.4 API, autorisation et MCP
- `ApiAuthorizationService.requireAdmin` / `requireZone` sont les seuls contrôles d'autorisation. Ils seront réutilisés tels quels.
- `InternalServiceClient` appelle CORE avec `X-Internal-Service-Token` et convertit les erreurs en `ApiException(status, code, message)`.
- `McpToolRegistry` contient bien le TODO `getActiveAlerts`.
- `McpServer` marque **tous** les outils avec `readOnlyHint: true, destructiveHint: false, openWorldHint: false` (ligne 156). L'annotation devra venir de chaque outil pour que `requestClimateAction` soit marqué non lecture seule.
- Le prompt système est la constante Java `AiChatService.SYSTEM_PROMPT`, utilisée par `@SystemMessage(SYSTEM_PROMPT)`. Pour le versionner, il faut passer par un `systemMessageProvider` d'`AiServices`.
- Le jeton du service d'ingestion est vérifié par `ServiceTokenFilter` (`X-Service-Token` / `INGEST_SERVICE_TOKEN`). Un filtre distinct sera écrit pour `X-Control-Token` / `CONTROL_SERVICE_TOKEN`.

### 3.5 LangChain4j 1.24.1 (vérifié dans les JAR)
- `dev.langchain4j.model.chat.listener.ChatModelListener` (`onRequest`, `onResponse`, `onError`) existe.
- `ChatModelResponseContext.chatResponse().metadata().tokenUsage()` expose `TokenUsage` (`inputTokenCount`, `outputTokenCount`).
- Les trois fournisseurs utilisés acceptent `listeners(List<ChatModelListener>)` :
  - `OllamaChatModel` ;
  - `OpenAiChatModel` ;
  - `GoogleAiGeminiChatModel`.

### 3.6 Planificateur
- WildFly démarre avec `standalone.xml`, dont le sous-système `ee` fournit le `ManagedScheduledExecutorService` par défaut (Jakarta Concurrency).
- Aucun code n'utilise encore `@Schedule` ni `@Resource`. CORE utilisera `@Resource ManagedScheduledExecutorService` pour la tâche périodique (expiration, délais des commandes, vérification de l'effet).
- Toute la logique est appelable directement avec une `Clock` injectée, pour les tests. L'expiration est aussi revérifiée à chaque transition.

### 3.7 Passerelle, broker et Node-RED (composants P1)
- La passerelle gère **un** appareil par processus et se connecte au broker avec le compte de cet appareil.
  - En production (8883), l'ACL `pattern ... %u` impose que l'actionneur `sim-hvac-02` se connecte avec **son propre** compte pour lire `.../sim-hvac-02/cmd`.
  - Décision : l'actionneur simulé tourne dans le même processus que `sim-bme280-02` (c'est nécessaire au couplage physique simulé), mais avec **une seconde connexion MQTT** et ses propres identifiants (`MQTT_ACTUATOR_USERNAME` / `MQTT_ACTUATOR_PASSWORD`, jamais dans le fichier).
- `mosquitto.prod.conf` utilise les mêmes fichiers `acl.devices` / `acl.internal` que le DEV, donc modifier ces deux fichiers met aussi à jour la production. Le broker de DEV est anonyme et sans ACL (127.0.0.1 uniquement).
- `flows.json` contient un seul onglet (« Smart Museum - ingestion (P1) »). Le pont de commandes sera un **nouvel onglet**, sans toucher aux nœuds existants.

### 3.8 PWA admin (composant P3)
- `AdminApp.jsx` (ligne 18) le confirme : « No thresholds endpoint exists ». En mode API, la page `thresholds` est retirée du menu (`API_NAV`), et `adminDataSource.js` renvoie `thresholds: []`.

## 4. Outils absents de ce poste (conséquences)

| Outil | Présent | Conséquence |
|---|---|---|
| Docker | Non | Impossible de lancer localement MongoDB, Mosquitto et Node-RED via Compose |
| MongoDB, WildFly 42 | Non | La démonstration de bout en bout réelle (phase 8) demande ces services |
| actionlint, ShellCheck | Non | Contrôlés par le CI (`ci.yml` les exécute déjà) |

La démonstration de bout en bout de la phase 8 sera fournie sous forme de script. Elle ne pourra être **exécutée** que sur un poste équipé de Docker (ou sur le serveur de DEV). Le rapport final distinguera clairement ce qui a été exécuté de ce qui ne l'a pas été.

## 5. Écarts avec le cahier des charges et décisions

| # | Point du cahier des charges | Décision | Raison |
|---|---|---|---|
| D1 | Seuils « même modèle JNoSQL que `ZoneEntity` » | Respecté : `ZoneThresholdEntity`, `@Id` composite `zoneId:property` | Un document par zone et par propriété, comme demandé |
| D2 | Transitions atomiques | Alertes, propositions, commandes et arrêt d'urgence passent par le **pilote MongoDB** déjà embarqué (`findOneAndUpdate` conditionné par `state` et `version`, index uniques partiels), derrière une interface `ControlStore` avec une implémentation en mémoire pour les tests unitaires | Section 3.3 ; même mécanisme éprouvé que `MongoConversationPersistence` |
| D3 | Alerte sans actionneur : « la proposition dit aucun actionneur disponible » | Aucune proposition non exécutable n'est créée. L'alerte porte `actionNote = "aucun actionneur disponible"`, visible dans l'API, la PWA et les outils MCP | Une proposition sans appareil ne pourrait être ni approuvée ni exécutée et fausserait les métriques HITL |
| D4 | Paramètres d'action | Seules les alertes **hors plage de température** produisent une proposition `CLIMATE_SET_TARGET` (l'unité CVC simulée ne règle que la température). Les alertes d'humidité et de vitesse de variation restent des alertes | Aucun actionneur d'humidité n'existe |
| D5 | Exécution d'une proposition | Une proposition approuvée produit **deux commandes ordonnées** sur la même unité : `setMode` (`cool` ou `heat`), puis `setTargetTemperature`. Elle n'est `DONE` qu'après les deux acquittements `DONE` et la vérification de l'effet | La TD demandée déclare deux actions distinctes |
| D6 | Limite de vitesse dans la politique | La consigne vaut `threshold.target`, bornée par les limites absolues et celles de la TD. `maxRatePerHour` est transmis comme `rampLimitPerHour`, et le risque de variation rapide est signalé | Une consigne intermédiaire (par exemple 25,5 °C) ne ferait jamais revenir la salle dans sa plage et ne permettrait pas de résoudre l'alerte |
| D7 | Simulation | Le simulateur est **accéléré** (0,3 °C par lecture par défaut) pour que la boucle se voie en quelques minutes | Documenté comme limite : ce n'est pas un modèle thermique réel |
| D8 | Démonstration de bout en bout | Elle sera fournie sous forme de script et exécutée seulement si un environnement avec Docker est disponible. Sinon, elle est marquée NON EXÉCUTÉE. Une chaîne de bout en bout **dans la JVM** (seuil → alerte → proposition → décision → commande → acquittement → vérification) sera testée dans `mvn verify` | Section 4 |
| D9 | « Appareil `active` et en ligne » à la re-validation | Le statut MQTT retenu de chaque appareil (`museum/v1/{zone}/{device}/status`, `online` ou LWT `offline`) est relayé par l'onglet Contrôle de Node-RED vers `POST /api/control/devices/{id}/presence` (jeton de contrôle). Un acquittement reçu marque aussi l'appareil en ligne. Sans statut connu, l'appareil est considéré **hors ligne** | Le backend ne suivait pas la présence : `status` n'était lu que par un nœud de débogage, et l'actionneur n'envoie pas de mesures (`lastSeenAt` reste vide). Nœuds ajoutés uniquement dans l'onglet Contrôle |
| D10 | `CONTROL_ENABLED` | **false par défaut** dans le code et en PROD (`create-secrets.sh`, `prod.env.example`), `true` dans `dev.env.example`. Coupé, rien n'est mis en file ni envoyé, et toute approbation passe `BLOCKED` | Sûr par défaut, sans déploiement en production dans ce travail |
| D11 | Re-validation « condition toujours vraie » | En plus de l'alerte ouverte, la mesure fraîche doit être du bon côté de la consigne (au-dessus pour `cool`, en dessous pour `heat`) | Empêche une action devenue contraire à la situation, y compris après une modification humaine du mode |
| D12 | Nouveau déclenchement après une décision humaine | Une alerte déjà traitée (rejet, blocage, échec, exécution) ne recrée pas de proposition POLICY à chaque mesure ; seule une proposition **expirée** peut être recréée. L'humain peut toujours demander une action par l'assistant (phase 4) | Évite de reproposer en boucle une action que l'ADMIN vient de refuser |
| D13 | Paramètres modifiés par l'humain | Uniquement `mode` (`cool`/`heat`) et `targetTemperature`. Toute valeur hors bornes donne **400 INVALID_PARAMETERS**, sans bornage silencieux. Règle des quatre yeux : une modification annule les approbations précédentes | L'humain doit savoir exactement ce qui sera exécuté |
| D14 | Rappel `/dispatched` | Idempotent pour une commande déjà `DISPATCHED` ou `DONE` (l'actionneur peut acquitter avant ce rappel) ; 409 pour une commande annulée, expirée ou refusée | Pas de faux rejet dans le journal du pont |
| D15 | Arrêt d'urgence | L'arrêt annule les commandes encore en file de la zone, et leur proposition passe `FAILED` (« arrêt d'urgence de la zone »). La reprise ne relance rien. Une commande déjà publiée ne peut pas être rappelée | Plus sûr que de garder des commandes en attente qui partiraient à la reprise |
| D16 | Import de l'environnement DEV (`Import-MuseumEnvironment.ps1`) | La liste des variables autorisées accepte `CONTROL_*`, `HITL_*`, `CLIMATE_CRITICAL_FACTOR` et les `AI_*` / `MCP_*`. Ces dernières figuraient déjà dans `dev.env.example`, mais le script les refusait (« unsupported variable name ») | Défaut existant corrigé au passage. `CONTROL_SERVICE_TOKEN` et `AI_API_KEY` sont aussi effacés en fin de script avec les autres secrets |
| D17 | Arguments de `requestClimateAction` | `zoneId`, `goal` (`auto`, `cool` ou `heat`) et `reason` (1 à 300 caractères), avec `additionalProperties: false`. **Aucun paramètre d'action** : CORE choisit l'actionneur pilotable de la zone et calcule la consigne avec `PolicyEngine.plan` à partir de la dernière mesure fraîche et du seuil. Un objectif contraire à la mesure, ou une température dans la plage, donne `NOT_NEEDED` sans proposition. Sans seuil, sans mesure de moins de 15 min ou sans actionneur, la réponse est **409 NOT_ACTIONABLE** | Le modèle n'exprime qu'une intention ; aucune valeur venant du LLM n'atteint une commande |
| D18 | Qui peut demander par l'assistant | Tout utilisateur de la zone (CLIENT ou ADMIN), au nom de l'utilisateur authentifié (`requestedBy` vient du jeton). Seul un ADMIN décide. Avec la règle des quatre yeux, le demandeur ne peut pas approuver sa propre demande | Une demande n'est qu'une proposition `PENDING` ; une seule proposition active par actionneur (index unique), donc pas de multiplication |
| D19 | Proposition déjà active | Une proposition AGENT encore `PENDING` sans décision est recalculée (`UPDATED`). Une proposition POLICY, déjà décidée ou en cours, reste telle quelle (`EXISTING`). Une proposition expirée est remplacée | Correspond à « crée ou met à jour une proposition `PENDING` », sans jamais écraser une décision humaine |
| D20 | Texte libre écrit par un modèle ou un utilisateur | Le motif de la demande (`requestReason`, nettoyé et tronqué) et l'explication de l'agent sont stockés et montrés à l'humain, mais **jamais renvoyés au modèle** par les outils MCP, jamais transmis au modèle qui explique, et le motif est masqué (`reason=***`) dans la piste d'audit MCP. Les outils n'exposent pas non plus l'identité des décideurs ni des auteurs des seuils | Coupe la chaîne d'injection indirecte (un modèle qui relirait ce qu'un autre a écrit) et limite les données personnelles envoyées au fournisseur |
| D21 | Explication pour l'humain | `POST /api/actions/{id}/explain` (ADMIN de la zone). Les preuves sont lues par MCP au nom de l'administrateur (alertes, mesures, seuils, extraits de guides). Le modèle n'a **aucun outil** : il ne peut que rédiger un texte. En mode mock, ou si le modèle échoue, l'explication est construite par le code (mode `fallback` signalé). Seuls le texte, les sources et la date sont écrits | « Un échec du LLM ne bloque jamais la décision HITL » ; la proposition reste décidable sans explication |
| D22 | Écriture concurrente d'une explication et d'une décision | L'explication passe par le même compare-and-set (version). Une décision qui perd contre une écriture **sans décision** (explication, recalcul par la politique) est rejouée automatiquement (3 tentatives au plus) ; contre une autre décision, la réponse reste 409 | Une explication ne doit jamais faire échouer une approbation ou un rejet |
| D23 | Arguments cachés envoyés par un modèle | Le serveur MCP rejette tout argument hors schéma (JSON-RPC -32602). Le client MCP de LangChain4j fait alors échouer le tour et l'assistant répond **503 AI_UNAVAILABLE**, sans rien écrire | Refus fermé, testé avec le vrai client LangChain4j ; c'est le comportement déjà en place pour les outils de lecture |
| D24 | Tests existants modifiés | Trois assertions anciennes décrivaient la règle « tous les outils en lecture seule » ou « pas de `getActiveAlerts` » (`McpServerTest` ×2, `AiMcpSecurityBindingTest`). Elles ont été **mises à jour, pas supprimées** : elles vérifient maintenant que seul `requestClimateAction` n'est pas en lecture seule | La Phase 4 change explicitement cette règle |
| D25 | Granularité d'une exécution `ai_runs` | Une exécution = un tour de conversation ou une explication, qui agrège ses appels au modèle (`llmCalls`, jetons cumulés). Les tours en mode mock sont aussi enregistrés (`model=mock`, `llmCalls=0`) | La spécification dit « pour chaque appel » ; un tour avec outils fait plusieurs appels, et c'est le tour que l'utilisateur note (feedback) et que le `runId` de la réponse désigne |
| D26 | Jetons et erreurs du fournisseur | Écouteur `ChatModelListener` enregistré sur chaque modèle de `buildModel` ; il ajoute à l'exécution en cours, portée par un `ThreadLocal` posé autour de l'appel synchrone. Latence des outils : `ToolExecution.duration()` avec le modèle, chronométrage en mode mock | Vérifié dans LangChain4j 1.24.1 ; testé avec un vrai `OpenAiChatModel` contre un faux fournisseur local |
| D27 | Pseudonymisation | `userIdHash` = HMAC-SHA256 tronqué (32 hex) avec une clé dérivée de `INTER_SERVICE_TOKEN`, jamais stockée | Un simple SHA-256 d'un identifiant se retrouve par dictionnaire |
| D28 | Retours (feedback) | Collection séparée `ai_feedback` (un document par exécution, `_id = runId`, même TTL), car le motif est du texte libre. Seul l'auteur note son exécution ; tout autre utilisateur reçoit le même 404 qu'une exécution inconnue. Le motif n'est jamais journalisé | `ai_runs` reste strictement sans texte |
| D29 | Rejet HITL d'une proposition expliquée | Le rejet ajoute un retour `down` (source `HITL_REJECTION`, avec le motif) sur l'exécution qui a produit l'explication (`explanationRunId`). Jamais bloquant pour la décision | Spécification 8.3 ; la décision humaine ne dépend pas du stockage LLMOps |
| D30 | Indicateurs HITL | Calculés dans CORE (`GET /internal/core/control/metrics`) puis joints par l'API. Motifs de rejet : 10 plus fréquents, nettoyés, 80 caractères au plus (texte d'administrateur, ADMIN seulement). Si CORE ne répond pas, les indicateurs LLM restent servis avec une note | CORE possède les propositions ; l'API ne lit pas la base CORE |
| D31 | Agrégation des indicateurs | En Java sur les documents de la période (au plus 20 000 exécutions, 92 jours, drapeau `truncated`), percentiles au rang le plus proche | Volumes de ce projet ; pas de pipeline d'agrégation MongoDB à maintenir |
| D32 | Durée de conservation modifiée | Si `AI_RUNS_TTL_DAYS` change, l'index TTL existant est mis à jour par `collMod` au lieu de faire échouer `createIndex` (conflit d'options) | Sinon toute écriture d'exécution échouerait après un changement de configuration |
| D33 | Historique en mode mock | Le mode mock appelle maintenant `getHistoricalMeasurements` pour les questions d'historique (« historique », « hier », « tendance », « history », « trend »…) | Sans cela, la catégorie « questions historiques » de l'évaluation n'était pas représentable hors ligne |
| D34 | Évaluation | Notation entièrement déterministe ; **pas de LLM juge** (facultatif dans la spécification, non implémenté). Le mode live sert le MCP sur 127.0.0.1 avec les données de test ; il n'est lancé que manuellement (`workflow_dispatch`, environnement `llm-eval`) | Pas de coût ni de secret en CI ordinaire ; un juge LLM ne doit jamais être la seule barrière |
| D35 | IT MongoDB de l'API en CI | Le job `mongo-integration` attend `build-and-validate` (qui enregistre le cache Maven complet) puis lance aussi `MongoAiRunStoreIntegrationTest` | Sans cela le nouvel IT ne tournerait jamais ; l'attente évite le cache incomplet qui provoquait des HTTP 429 |

## 6. Plan de livraison (un commit et un push par phase)

| Phase | Contenu |
|---|---|
| 0 | Ce document |
| 1 | Seuils et surveillance du climat dans CORE, API publique (seuils, alertes), tests |
| 2 | Actionneur simulé (passerelle), ACL Mosquitto, onglet Node-RED du pont de commandes, actions dans la TD côté CORE, tests |
| 3 | Couche HITL (propositions, machine à états, politique, file de commandes, arrêt d'urgence, configuration), tests dont la concurrence |
| 4 | Nouveaux outils MCP, comportement de l'assistant, explications, mode mock, tests d'injection |
| 5 | LLMOps : registre de prompts, traçage `ai_runs`, métriques, feedback, banc d'évaluation (≥ 40 cas), workflow `llm-eval.yml` |
| 6 | PWA admin (Alertes, Actions, Seuils, AI Ops) et PWA client (alertes, feedback), tests |
| 7 | OpenAPI, Postman, documentation en français |
| 8 | Validation complète, script de démonstration, rapport final |
