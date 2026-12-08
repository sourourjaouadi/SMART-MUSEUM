# Migration de la production vers Ubuntu 26.04 LTS

Date : 8 décembre 2026. Responsable : Yasmine (infrastructure).

## Résultat

| Élément | Avant | Après |
|---|---|---|
| Instance EC2 | `i-08082256c8d1f3948` (Ubuntu 24.04.5) | `i-08bfb406b871e0ba7` (Ubuntu 26.04.1 LTS) |
| Type, région | c7i-flex.large, eu-north-1a | identique |
| IP publique | Elastic IP 13.50.54.130 | même Elastic IP (déplacée) |
| Disques | racine 20 Gio + données 20 Gio, gp3 chiffrés | identique (nouveaux volumes chiffrés) |
| Java / WildFly | OpenJDK 21.0.13.1 / WildFly 42.0.0.Final | identique |
| MongoDB | mongo:7 (Docker 29.1.3) sur `/srv/smart-museum` | identique |
| Release | `e9d266a` (CI 46531255514) | même release, mêmes SHA-256 |
| Coupure | — | environ 1 minute (gel 00:12:26 UTC, IP déplacée vers 00:13) |

L'ancienne instance est conservée arrêtée, renommée `smart-museum-ubuntu2404-rollback` : c'est le plan de retour.

## Principe

Pas de mise à niveau sur place (`do-release-upgrade`) du serveur de production : une nouvelle instance
26.04 est construite à côté avec les scripts du dépôt, testée, puis l'Elastic IP est déplacée. Le
serveur 24.04 reste intact jusqu'à la fin de la période de validation.

## Compatibilité vérifiée sur 26.04

| Composant | Paquet 26.04 | Résultat |
|---|---|---|
| Java 21 | `openjdk-21-jre-headless` 21.0.13.1 | même version qu'en 24.04 |
| WildFly | 42.0.0.Final (zip vérifié SHA-1) | démarre, 5 WAR déployés |
| Docker / Compose | `docker.io` 29.1.3, `docker-compose-v2` 2.40.3 | MongoDB 7 sain |
| certbot | 4.0.0 | émission et renouvellement à blanc OK |
| ufw, openssl, curl | paquets standards | OK |
| ShellCheck (CI) | 0.11.0 | aucun avertissement |
| Tests `deployment/tests/*.sh` | — | 11 suites, 242 tests, 0 échec sur 26.04 |

Changements de scripts : `setup-server.sh`, `m5-bootstrap.sh` et `m5-readiness.sh` acceptent Ubuntu
24.04 et 26.04 (fonction `check_os` de `lib.sh`) ; `deployment/aws/m4-provision.sh` utilise l'image
Canonical 26.04 (`/aws/service/canonical/ubuntu/server/26.04/stable/current/amd64/hvm/ebs-gp3/ami-id`).

## Procédure suivie (reproductible)

1. Lancer l'instance : AMI Canonical 26.04, c7i-flex.large, même sous-réseau et groupe de sécurité,
   IMDSv2 obligatoire, racine et `/dev/sdf` en gp3 chiffrés (`/dev/sdf` conservé à la suppression).
   Les clés SSH publiques autorisées sont reprises de l'ancien serveur (cloud-init).
2. `prepare-data-volume.sh --volume-id <vol> --format` : disque de données monté sur `/srv/smart-museum`.
3. Dépôt dans `/srv/smart-museum/SMART-MUSEUM` (même chemin que le workflow de déploiement).
4. Copie root à root, sans passer par le disque d'un poste : `/etc/smart-museum` (secrets),
   `/etc/letsencrypt` et les clés d'hôte SSH (`/etc/ssh/ssh_host_*`). Les clés d'hôte identiques
   gardent valides le `known_hosts` épinglé du déploiement GitHub et ceux de l'équipe.
5. `m5-bootstrap.sh apply` : paquets, WildFly, configuration, pare-feu, swap, MongoDB, service.
6. Restauration d'une sauvegarde de la nuit, déploiement de la release courante, tests sur le
   serveur (API, Admin, redirection `client` → `www`, HSTS).
7. `install-backup-timer.sh` et `install-healthcheck.sh`.
8. Bascule : arrêt de WildFly et des timers sur l'ancien serveur (plus aucune écriture), sauvegarde
   finale `backup-db.sh`, restauration sur le nouveau (SHA-256 identiques), déplacement de l'Elastic IP.
9. `enable-https.sh` : certificat Let's Encrypt avec `www` ajouté, test de renouvellement.
10. `deploy-wars.sh` puis `runtime-acceptance.sh` et `healthcheck.sh` sur le nouveau serveur.
11. Alarmes CloudWatch `smart-museum-auto-recover` et `smart-museum-auto-reboot` repointées sur la
    nouvelle instance ; ancienne instance arrêtée.

## Plan de retour (rollback)

À utiliser si un problème bloquant apparaît sur le serveur 26.04.

1. Sur le nouveau serveur : `sudo systemctl stop smart-museum-wildfly`, puis sauvegarde
   `sudo deployment/production/backup-db.sh /srv/smart-museum/backups/retour-<date>.archive.gz`.
2. Démarrer l'ancienne instance `smart-museum-ubuntu2404-rollback` (`i-08082256c8d1f3948`).
3. Copier la sauvegarde vers l'ancien serveur et la restaurer
   (`CONFIRM=RESTORE backup-db.sh --restore <fichier>`), puis `systemctl start smart-museum-wildfly`.
4. Réassocier l'Elastic IP `eipalloc-0e3d83418b80da541` à `i-08082256c8d1f3948`
   (`aws ec2 associate-address --allow-reassociation`).
5. L'ancien serveur ne connaît pas `www` : remettre `CLIENT_HOST=client.smartmuseum-iot.me`, ou
   y passer `git pull` puis la configuration `www` (`configure-wildfly.sh`, `enable-https.sh`).
6. Repointer les deux alarmes CloudWatch sur `i-08082256c8d1f3948`.

Durée estimée : 10 minutes. Les deux serveurs ont les mêmes clés d'hôte SSH, le déploiement GitHub
fonctionne sur l'un comme sur l'autre.

## Après la période de validation

Après une semaine sans incident : créer un instantané du disque de données de l'ancienne instance,
puis supprimer l'instance et ses volumes (coût d'une instance arrêtée : environ 3 USD par mois de
stockage EBS).
