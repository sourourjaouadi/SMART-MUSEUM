# Rapport de validation RAG — guides de conservation

**Date :** 2026-12-06  
**Périmètre :** priorité 2, RAG de conservation préventive (assistant Gemini)  
**Statut :** terminé, validé en déterministe et avec le fournisseur Gemini réel

## 1. Résumé

Le RAG existant a été conservé et rendu exploitable en production sans changer l'architecture :

- `GuidanceIndex`, les trois guides Markdown, le découpage en paragraphes et le repli par mots-clés
  restent en place ;
- les embeddings Gemini sont activés uniquement par `AI_EMBEDDING_MODEL` et sont indépendants du
  modèle de conversation `AI_MODEL` ;
- les 13 extraits sont embeddés une seule fois par instance, puis chaque question est embeddée ;
- la méthode réellement utilisée (`embeddings` ou `keywords`) est exposée par `diagnostics()` et
  journalisée ; une panne d'embedding ne casse jamais l'assistant ;
- des tests déterministes, des tests d'acceptation et deux tests réels opt-in couvrent le parcours ;
- aucun guide simulé n'a été ajouté, aucun service externe (Qdrant, Docker, etc.) n'a été introduit.

La validation réelle a utilisé `gemini-embedding-001` et le modèle de conversation
`gemini-3.5-flash-lite`. Les embeddings réels ont indexé 13 extraits et retrouvé les bonnes fiches en
français et en anglais, avec des scores de similarité de 0,874 à 0,893.

## 2. Architecture conservée

```text
Question utilisateur
  -> AiChatService.retrieveGuidance(question)
  -> GuidanceIndex.search(question, 5)
       -> chargement paresseux des 3 guides (13 paragraphes)
       -> embeddings des 13 extraits (une seule fois)
       -> InMemoryEmbeddingStore
       -> embedding de la question
       -> recherche cosinus, score minimal 0,3, top 5
       -> si indisponible/échoue/aucun résultat : keywordSearch
  -> contexte JSON non fiable injecté dans le prompt
  -> modèle de conversation via le client MCP LangChain4j
  -> réponse + sources + sourceReferences
  -> conversation MongoDB + affichage PWA
```

Éléments préservés :

| Élément | État |
|---|---|
| `GuidanceIndex` et son API `search(query, k)` | conservés |
| Trois guides approuvés et métadonnées `Source :` | conservés |
| Parsing Markdown et découpage par paragraphe | conservés |
| Embeddings optionnels et `InMemoryEmbeddingStore` | conservés |
| Repli par mots-clés, insensible aux accents | conservé et vérifié |
| Récupération par question et injection dans le prompt | conservées |
| `sources`, `sourceReferences`, persistance et PWA | conservés, sans changement de contrat |
| MCP, authentification et conversations | inchangés |
| Qdrant, Docker, nouveau service, nouvelle dépendance | aucun ajout |
| Version LangChain4j | inchangée (1.24.1) |

## 3. Corpus et guides

Le corpus reste composé des trois fiches de `middleware/api/src/main/resources/guides/` :

| Fiche | Extraits | Source citée |
|---|---:|---|
| `temperature-humidite.md` | 5 | ASHRAE et ICC, résumé rédigé par l'équipe |
| `lumiere-uv.md` | 4 | ICC, résumé rédigé par l'équipe |
| `poussieres-vibrations.md` | 4 | ICC, résumé rédigé par l'équipe |
| **Total** | **13** | |

Ce sont des **résumés de travail de l'équipe**, pas des reproductions de textes officiels. La revue de
couverture n'a pas montré de lacune justifiant un guide simulé supplémentaire : humidité/température,
lumière/UV et poussières/polluants/vibrations couvrent les scénarios demandés. Les sujets absents
(insectes, moisissures actives, manipulation, emballage) restent hors périmètre et ne sont pas
présentés comme documentés.

## 4. Embeddings et configuration

| Variable | Rôle |
|---|---|
| `AI_MODEL` | modèle de **conversation** uniquement ; jamais réutilisé pour les embeddings |
| `AI_EMBEDDING_MODEL` | active les embeddings RAG ; vide = recherche par mots-clés |
| `AI_API_KEY` | clé du fournisseur, jamais journalisée |
| `AI_BASE_URL` | endpoint ; en Gemini, défaut `https://generativelanguage.googleapis.com/v1beta` |

Modèles Gemini vérifiés avec la clé de test :

- `gemini-embedding-001` (modèle documenté et utilisé pour la validation) ;
- `gemini-embedding-2` ;
- `gemini-embedding-2-preview`.

Les trois ont renvoyé des vecteurs de 3072 dimensions. Le modèle d'embedding est construit avec un
délai de 30 s, `maxRetries(0)` et les journaux de requête/réponse désactivés. Le RAG ne déduit jamais
le modèle d'embedding de `AI_MODEL`.

## 5. Résultats des tests

### 5.1 Suite middleware complète (sans clé, sans Internet)

Commande exécutée depuis `middleware` : `mvn test`.

| Module | Tests | Passés | Ignorés | Échecs |
|---|---:|---:|---:|---:|
| CORE | 55 | 55 | 0 | 0 |
| IAM | 16 | 16 | 0 | 0 |
| API | 128 | 116 | 12 | 0 |
| **Total** | **199** | **187** | **12** | **0** |

Les 12 tests ignorés sont les tests opt-in : 2 `GeminiSmokeTest`, 1 `GeminiEmbeddingSmokeTest` et
9 tests MongoDB d'intégration. La suite standard ne demande donc aucune clé et aucun accès Internet.

### 5.2 Tests RAG déterministes

| Classe | Tests | Résultat |
|---|---:|---|
| `GuidanceIndexEmbeddingTest` | 7 | 7/7 |
| `RagAcceptanceTest` | 11 | 11/11 |
| **Total focalisé** | **18** | **18/18** |

Les tests utilisent `FakeEmbeddingModel`, un modèle déterministe à trois dimensions. Ils prouvent
notamment que les 13 extraits sont embeddés une seule fois, que chaque question est embeddée, que la
recherche vectorielle est réellement utilisée et que le repli reste sûr.

### 5.3 Tests réels opt-in Gemini

| Test | Résultat | Preuve |
|---|---|---|
| `GeminiEmbeddingSmokeTest` | 1/1 | 13 extraits indexés, méthode `embeddings`, questions FR/EN, redémarrage |
| `GeminiSmokeTest` | 2/2 | modèle réel, flux assistant complet, RAG et MCP, `mode=gemini` |

Détails de l'embedding réel :

```text
method=embeddings
model=gemini-embedding-001
chunks=13
indexed=13
humidité (FR)        : score 0.891, Guide température et humidité relative
lumière/UV (EN)      : score 0.874, Guide lumière et ultraviolets
poussières/vibrations: score 0.893, Guide poussières, polluants et vibrations
redémarrage          : 13 chunks ré-indexés, méthode embeddings
```

Détails du flux assistant réel :

```text
provider=google-gemini
model=gemini-3.5-flash-lite
mode=gemini
answerLength=145
tools=[getLatestMeasurements]
sources=[Guide température et humidité relative, Guide poussières, polluants et vibrations]
```

Le contexte RAG a bien été embeddé et injecté ; les sources sont revenues dans la réponse. Aucun
secret, aucune question complète et aucun prompt complet n'ont été affichés ou journalisés.

### 5.4 PWA et packaging

| Vérification | Résultat |
|---|---|
| PWA Node (`node --test`) | 52/52 |
| PWA Vitest | 25/25 |
| `mvn -DskipTests package` | BUILD SUCCESS (contrats + 3 WAR : CORE, IAM, API) |
| `git diff --check` | aucune erreur |

La PWA et les contrats n'ont pas été modifiés dans ce lot ; leurs tests restent verts.

## 6. Scénarios d'acceptation RAG

| Scénario | Comportement observé |
|---|---|
| Humidité, question française | méthode `embeddings`, fiche température/humidité en tête, extraits avec `Source :` |
| Humidité, question anglaise | méthode `embeddings`, fiche température/humidité en tête |
| UV, questions française et anglaise | méthode `embeddings`, fiche lumière/UV en tête, extraits UV |
| Poussières et vibrations, question française | méthode `embeddings`, fiche poussières/polluants/vibrations en tête |
| Paraphrase anglaise sans vocabulaire commun | méthode `embeddings`, fiche température/humidité ; mots-clés seuls sans résultat |
| Question hors sujet (« capitale de la France ») | 0 résultat, méthode `keywords`, aucune source trompeuse |
| `AI_EMBEDDING_MODEL` absent | méthode `keywords`, humidité française retrouvée, paraphrase anglaise non retrouvée |
| Panne du fournisseur d'embedding | repli `keywords`, assistant non interrompu, diagnostic d'échec |
| Identifiants invalides | repli `keywords`, clé et paramètre `?key=` remplacés par `***` dans les journaux |
| Métadonnées de source | chaque `Hit` a un titre, une référence `Source ... Smart Museum`, un texte et un score > 0,3 |
| Redémarrage / ré-indexation | nouvelle instance : 13 extraits embeddés à nouveau, recherche `embeddings` fonctionnelle |

## 7. Diagnostics et attribution

`GuidanceIndex.diagnostics()` expose :

- `retrievalMethod` : méthode réellement utilisée par le dernier `search` ;
- `indexedChunks` : 13 avec le corpus actuel ;
- `lastResultCount` : nombre de résultats du dernier `search` ;
- `embeddingInitialized` et `embeddingInitializationFailed` ;
- `embeddingModel` : identifiant du modèle, jamais la clé.

Une correction importante a été apportée : auparavant, un store initialisé pouvait faire croire à une
récupération vectorielle alors qu'une erreur d'embedding de la question avait replié la recherche sur
les mots-clés. Désormais `method()` décrit le **dernier chemin réellement utilisé** ; les tests
vérifient explicitement qu'une panne ou une question sans correspondance ne revendique jamais
`embeddings`.

Les journaux sont bornés :

```text
Guidance index: method=embeddings model=gemini-embedding-001 chunks=13
Guidance embeddings unavailable (model=...): RuntimeException: ... ***; keyword retrieval active.
```

Chaque résultat porte `title`, `reference`, `text` et `score`. L'assistant renvoie ces champs dans
`sourceReferences`, les conserve avec le message assistant et la PWA les affiche comme avant. Le champ
`sources` reste la liste des titres pour compatibilité.

## 8. Limites

- Les vecteurs sont uniquement en mémoire : perdus au redémarrage, ré-indexés au premier `search`,
  non partagés entre instances WildFly et non stockés dans MongoDB. Ce choix évite Qdrant et tout
  service supplémentaire, mais ne convient pas à un très gros corpus ou à une mise à l'échelle
  horizontale sans nouvelle conception.
- La première recherche paie l'indexation des 13 extraits ; chaque question paie un appel d'embedding
  (latence, quota, coût éventuel).
- Le repli par mots-clés est lexical, insensible aux accents ; il ne généralise pas une paraphrase et
  n'est pas réellement interlangue, même s'il peut reconnaître des cognates.
- Le corpus reste limité à trois guides et 13 extraits. Aucun guide simulé n'a été ajouté.
- `gemini-2.5-flash` est refusé par la clé de validation (HTTP 404, « no longer available to new
  users »). La validation de conversation utilise `gemini-3.5-flash-lite` ; ce point est propre au
  compte Google et ne remet pas en cause les embeddings.
- Les tests MongoDB d'intégration restent opt-in et n'ont pas été exécutés dans cette passe ; le test
  unitaire de persistance et les tests de conversation passent.
- Les tests réels Gemini restent opt-in (`-Dgemini.smoke=true`) et ne font pas partie de la CI
  ordinaire.

## 9. Fichiers modifiés

| Fichier | Nature |
|---|---|
| `middleware/api/src/main/java/tn/supcom/museum/api/ai/GuidanceIndex.java` | diagnostics, méthode réelle, usine d'embedding injectable, erreurs expurgées |
| `middleware/api/src/test/java/tn/supcom/museum/api/ai/FakeEmbeddingModel.java` | nouveau modèle déterministe de test |
| `middleware/api/src/test/java/tn/supcom/museum/api/ai/GuidanceIndexEmbeddingTest.java` | nouveaux tests d'embedding déterministes |
| `middleware/api/src/test/java/tn/supcom/museum/api/ai/RagAcceptanceTest.java` | nouveaux tests d'acceptation RAG |
| `middleware/api/src/test/java/tn/supcom/museum/api/ai/GeminiEmbeddingSmokeTest.java` | nouveau test réel opt-in |
| `DOCS/AI_MCP.md` | documentation RAG, embeddings, diagnostics, limites |
| `DOCS/RAG_TEST_REPORT.md` | ce rapport |
| `middleware/config/dev.env.example` | distinction `AI_MODEL` / `AI_EMBEDDING_MODEL` |
| `middleware/config/prod.env.example` | distinction `AI_MODEL` / `AI_EMBEDDING_MODEL` |

Aucun changement de contrat OpenAPI, de la PWA, de l'authentification, de MCP ou de la persistance des
conversations n'a été nécessaire. Pendant la validation, le commit `18dbb1d` est apparu dans
l'historique (auteur : `sourourjaouadi`) ; l'agent n'a exécuté ni `git commit`, ni `git push`, et n'a
pas réécrit l'historique.

## 10. Commandes PowerShell exécutées

Depuis `C:\Users\souro\Desktop\MBK project\middleware` :

```powershell
# Tests RAG déterministes
mvn -pl api -am "-Dtest=GuidanceIndexEmbeddingTest,RagAcceptanceTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test

# Suite middleware complète, sans clé ni Internet
mvn test

# Packaging
mvn -DskipTests package
```

Tests réels optionnels (la clé n'est jamais affichée) :

```powershell
$env:AI_API_KEY = $env:GEMINI_API_KEY
$env:AI_EMBEDDING_MODEL = "gemini-embedding-001"
$env:AI_MODEL = "gemini-3.5-flash-lite"

# Embeddings réels : 13 extraits, questions FR/EN, redémarrage
mvn -pl api -am "-Dtest=GeminiEmbeddingSmokeTest" "-Dgemini.smoke=true" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test

# Conversation + flux assistant complet avec RAG réel
mvn -pl api -am "-Dtest=GeminiSmokeTest" "-Dgemini.smoke=true" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

Depuis `C:\Users\souro\Desktop\MBK project\pwa-client` :

```powershell
npm test
```

Depuis la racine du dépôt :

```powershell
git diff --check
```

## 11. Conclusion

Le RAG de conservation est prêt pour la démonstration et pour un usage production limité :

- le chemin vectoriel Gemini est prouvé avec de vrais embeddings ;
- le repli par mots-clés reste disponible et honnêtement signalé ;
- les pannes fournisseur, les clés invalides et l'absence de configuration ne cassent pas l'assistant ;
- les sources sont attribuées, persistées et affichées ;
- les limites (mémoire, coût, corpus, redémarrage) sont explicites et documentées.

Aucune action de commit, de push ou de déploiement n'a été exécutée par l'agent. Le commit
`18dbb1d` présent dans l'historique a été créé pendant la validation (auteur : `sourourjaouadi`) et
n'a pas été poussé.
