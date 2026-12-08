# Domaines, certificats, CAA et HSTS

Date : 8 décembre 2026. Responsable : Yasmine (infrastructure). Vérifié depuis le serveur de
production (Ubuntu 26.04) et depuis l'extérieur.

## 1. Domaines

| Service | Adresse | Servi par |
|---|---|---|
| Client PWA | https://www.smartmuseum-iot.me | WildFly (hôte `smartmuseum-host`) |
| Ancienne adresse Client | https://client.smartmuseum-iot.me | redirection 301 vers `www`, chemin et paramètres conservés |
| Admin PWA | https://admin.smartmuseum-iot.me | WildFly |
| API | https://api.smartmuseum-iot.me/api | WildFly |
| Apex `smartmuseum-iot.me` | GitHub Pages | hors du serveur |

Enregistrements DNS (Namecheap) : `www`, `api`, `admin` et `client` en A vers l'Elastic IP
13.50.54.130 ; apex en A vers GitHub Pages ; MX vers la redirection de courrier de Namecheap.

Configuration : `CLIENT_HOST=www.smartmuseum-iot.me` et
`CLIENT_REDIRECT_HOSTS=client.smartmuseum-iot.me` dans `/etc/smart-museum/server.env`. La
redirection est un hôte WildFly dédié (`wildfly-client-redirect.cli.template`), sans proxy. Les
origines CORS de l'API acceptent `www`, `client` et `admin`.

Vérifié :

```
https://www.smartmuseum-iot.me/            200
https://admin.smartmuseum-iot.me/          200
https://api.smartmuseum-iot.me/api/health  200 {"mongo":"UP","status":"UP"}
https://client.smartmuseum-iot.me/zones    301 -> https://www.smartmuseum-iot.me/zones
http://client.smartmuseum-iot.me/          301 -> https://www.smartmuseum-iot.me/
http://www.smartmuseum-iot.me/             302 -> https://www.smartmuseum-iot.me/
```

## 2. Certificats Let's Encrypt

- Un certificat (lignée `smart-museum`) pour `www`, `admin`, `api` et `client` ; `client` reste
  dessus tant que la redirection existe.
- Émis par la méthode webroot, servi par WildFly ; le hook `install-public-cert.sh` recharge le
  certificat dans WildFly sans redémarrage après chaque renouvellement.
- Renouvellement automatique : `certbot.timer`, deux fois par jour ; test à blanc
  `certbot renew --dry-run` réussi le 8 décembre 2026.
- `enable-https.sh` ajoute un nom manquant au certificat et refuse un nom qui ne pointe pas
  encore vers le serveur.
- `runtime-acceptance.sh` vérifie le certificat pour chaque nom, sa validité de 14 jours au
  moins et la redirection 301.

## 3. Rapport de vérification CAA

Enregistrement ajouté à l'apex :

```
smartmuseum-iot.me.  CAA  0 issue "letsencrypt.org"
```

| Vérification | Résultat |
|---|---|
| Serveur DNS de Namecheap (`dns1.registrar-servers.com`) | `0 issue "letsencrypt.org"` |
| Résolveurs publics 1.1.1.1 et 8.8.8.8 | `0 issue "letsencrypt.org"` |
| Sous-domaines (`www`, `api`, `admin`, `client`) | aucun CAA propre : celui de l'apex s'applique |
| Émission Let's Encrypt après l'ajout du CAA | réussie le 8 décembre 2026 (certificat avec `www`) |
| Effet | seule Let's Encrypt peut émettre pour le domaine et ses sous-domaines |

GitHub Pages obtient aussi ses certificats chez Let's Encrypt : le CAA ne gêne pas l'apex.
Pour vérifier :

```
dig +short CAA smartmuseum-iot.me
```

## 4. HSTS

État actuel : `Strict-Transport-Security: max-age=31536000` (un an) sur `www`, `admin`, `api` et
`client`, en HTTPS uniquement. HTTP redirige vers HTTPS sur les quatre noms. Un en-tête
`X-Forwarded-Proto` forgé sur le port 80 n'évite pas la redirection.

### includeSubDomains

**Décision : non activé.**

- Sur `www`, `admin`, `api` ou `client`, la directive ne couvrirait que leurs propres sous-domaines,
  qui n'existent pas : aucun gain.
- Elle n'a d'intérêt que sur l'apex, qui couvrirait alors tous les noms du domaine. Or l'apex est
  servi par GitHub Pages, pas par le serveur, et son HTTPS ne fonctionne pas : GitHub présente un
  certificat `*.github.io`, et le HTTP n'est pas redirigé.
- Tout futur sous-domaine (par exemple un broker MQTT ou un tableau de bord) devrait être en HTTPS
  valide dès sa création, sinon il deviendrait inaccessible dans les navigateurs.

### Préchargement (preload)

**Décision : non éligible, non soumis.**

Exigences de hstspreload.org, et leur état actuel :

| Exigence | État |
|---|---|
| Certificat valide sur l'apex | non (certificat GitHub `*.github.io`) |
| Redirection HTTP vers HTTPS sur l'apex, même hôte d'abord | non (apex en HTTP 200) |
| Tous les sous-domaines en HTTPS, y compris `www` s'il existe | oui (`www`, `admin`, `api`, `client`) |
| En-tête HSTS sur l'apex en HTTPS | non |
| `max-age` d'au moins 31536000 | oui sur les sous-domaines |
| `includeSubDomains` | non (voir plus haut) |
| Directive `preload` | non |

Le préchargement est quasi irréversible : un retrait de la liste prend des mois à atteindre les
navigateurs. Pour un projet étudiant dont l'apex appartient à GitHub Pages, il n'est pas
recommandé.

Si l'équipe le voulait plus tard :

1. Servir l'apex en HTTPS valide : activer « Enforce HTTPS » dans GitHub Pages, ou faire pointer
   l'apex vers le serveur avec une redirection vers `www`.
2. Vérifier que chaque nom du domaine répond en HTTPS valide.
3. Envoyer sur l'apex `max-age=31536000; includeSubDomains` pendant quelques semaines sans problème.
4. Seulement ensuite, ajouter `preload` et soumettre le domaine sur hstspreload.org.
