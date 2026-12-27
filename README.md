# Projet de Fin de Module — Lumen E-Bank (Suite Bancaire Digitale)

**Auteur :** Elansari Mohamed Reda  
**Intitulé :** Suite et version finale du projet e-banque (microservices, sécurité OIDC, Kafka, Angular)

---

## Résumé

Ce dépôt présente la version finale du projet **Lumen E-Bank**, une plateforme de gestion de demandes de crédit conçue selon une architecture **microservices**. La solution couvre le parcours complet de la demande (dépôt, traitement, décision, notification) via deux canaux : un portail web Angular sécurisé et un bot Telegram intégré par MCP. Le système repose sur une communication événementielle avec Kafka, une projection temps réel pour le suivi conseiller, et une sécurisation centralisée avec Keycloak (OAuth2/OIDC).

La version livrée inclut également une refonte de l’interface frontend (thème bleu navy/sky, composants cohérents, responsive design) sans modification des contrats API ni du flux métier.

---

## 1. Contexte et objectifs

### 1.1 Contexte
Le projet vise à implémenter une solution bancaire distribuée réaliste, intégrant des contraintes d’architecture logicielle (découplage, scalabilité), de sécurité (authentification/autorisation) et de traitement événementiel (asynchronisme, idempotence).

### 1.2 Objectifs pédagogiques et techniques
- Concevoir une architecture microservices avec passerelle API et découverte de services.
- Sécuriser les accès par OAuth2/OIDC (Keycloak, rôles, JWT).
- Mettre en œuvre un flux événementiel Kafka (publication/consommation/rejeu).
- Implémenter un frontend Angular consommant des APIs sécurisées.
- Intégrer un canal conversationnel (Telegram) via MCP.
- Garantir la traçabilité, la cohérence métier et la robustesse (idempotence).

---

## 2. Périmètre fonctionnel

### 2.1 Acteur Client (`CLIENT`)
- Authentification via Keycloak (Authorization Code + PKCE).
- Création d’une demande de crédit (montant, durée, confirmation).
- Consultation des demandes personnelles et de leur statut.
- Liaison de compte Telegram par code à usage unique.
- Dépôt de demande via Telegram avec confirmation explicite (`CONFIRM`).
- Consultation des notifications de décision.

### 2.2 Acteur Conseiller (`ADVISOR`)
- Consultation des demandes (en attente, acceptées, refusées).
- Décision sur une demande (`ACCEPTED` / `REFUSED`) avec motif.
- Visualisation d’indicateurs (tableau de bord) alimentés par Kafka.
- Consultation de la chronologie des événements et du registre d’événements.

### 2.3 Canal Telegram / MCP
- Outils MCP exposés par `credit-service` pour la liaison et la soumission.
- Aucune demande créée sans confirmation explicite de l’utilisateur.
- Même service métier et mêmes règles de validation que le canal web.

---

## 3. Architecture de la solution

### 3.1 Vue d’ensemble
L’application est composée de :
- un **frontend Angular** (interface utilisateur),
- une **API Gateway** (point d’entrée),
- un **service de découverte** (Eureka),
- des **microservices métier** (`credit`, `notification`, `insight`, `telegram-mcp-bot`),
- **Keycloak** pour l’IAM,
- **Kafka** pour les événements,
- **PostgreSQL** pour la persistance.

![Architecture de la solution](docs/architecture.svg)

### 3.2 Flux de traitement (synthèse)
1. Le client soumet une demande (Web ou Telegram).
2. `credit-service` valide, persiste, puis publie un événement Kafka.
3. Le conseiller traite la demande ; la décision est persistée puis publiée.
4. `notification-service` et `insight-service` consomment les événements.
5. Le frontend affiche l’état, les notifications et les indicateurs.

### 3.3 Événements Kafka
- Topic principal : `lumen.credit.events`
- Types :
  - `CREDIT_REQUEST_CREATED`
  - `CREDIT_REQUEST_DECIDED`
- Propriétés importantes :
  - clé = `reference` (ordre par demande)
  - `eventId` unique (idempotence)
  - publication après commit transactionnel

---

## 4. Technologies utilisées

| Domaine | Technologies |
|---|---|
| Frontend | Angular 20 (standalone), TypeScript, RxJS, `angular-oauth2-oidc`, CSS |
| Backend | Java 17, Spring Boot 3.5, Spring Cloud, Spring Security (Resource Server JWT) |
| Messagerie | Apache Kafka (mode KRaft) |
| Base de données | PostgreSQL 16 |
| IAM | Keycloak 26 (OAuth2 / OIDC) |
| Conteneurisation | Docker Compose, Nginx |
| Build | Maven (multi-module), npm / Angular CLI |

---

## 5. Structure du dépôt

```text
.
├── frontend/                    # Application Angular (UI)
├── gateway-service/             # Passerelle API
├── discovery-service/           # Registre Eureka
├── credit-service/              # Domaine crédit + MCP + publication Kafka
├── notification-service/        # Consommation événements + notifications
├── insight-service/             # Projection Kafka + KPIs/timeline
├── telegram-mcp-bot/            # Bot Telegram / Sandbox
├── keycloak/                    # Configuration realm Keycloak
├── scripts/                     # Démarrage, démo, résilience
├── docs/                        # Architecture, captures, preuves
├── docker-compose.yml           # Orchestration
└── pom.xml                      # Build Maven parent
```

---

## 6. Déploiement et exécution

### 6.1 Prérequis
- Docker Desktop / Docker Engine + Docker Compose v2
- Ports disponibles : `4200`, `8090`, `8091`, `8092`, `8093`, `8094`, `8180`, `8761`, `9092`, `5433`

### 6.2 Démarrage

```powershell
docker compose up -d --build
```

Alternative (script avec attente de disponibilité) :

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/start-stack.ps1
```

### 6.3 Arrêt et réinitialisation

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/stop-stack.ps1
```

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/reset-stack.ps1
```

### 6.4 Accès aux services

| Service | URL |
|---|---|
| Frontend Angular | http://localhost:4200 |
| API Gateway | http://localhost:8090 |
| Keycloak | http://localhost:8180 (admin / admin) |
| Eureka | http://localhost:8761 |
| Credit Service | http://localhost:8091 |
| Notification Service | http://localhost:8092 |
| Insight Service | http://localhost:8093 |
| Telegram Bot / Sandbox | http://localhost:8094 |

---

## 7. Comptes de test (realm `lumenbank`)

| Rôle | Identifiant | Mot de passe |
|---|---|---|
| CLIENT | `amina.client` | `Amina2026!` |
| CLIENT | `youssef.client` | `Youssef2026!` |
| ADVISOR | `nadia.advisor` | `Nadia2026!` |

---

## 8. Validation et démonstration

### 8.1 Scénario fonctionnel end-to-end

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/demo-flow.ps1
```

### 8.2 Résilience Kafka (arrêt/redémarrage/rejeu)

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-kafka-resilience.ps1
```

Les artefacts de preuve sont disponibles dans `docs/evidence/`.

---

## 9. Sécurité (synthèse)

- **Authentification frontend** : OAuth2/OIDC Authorization Code + PKCE.
- **Autorisation backend** : Spring Security Resource Server (JWT Keycloak).
- **Rôles applicatifs** : `CLIENT`, `ADVISOR`, `MCP_BOT`.
- **Contrôle d’accès** : vérifications côté serveur (propriété des ressources, rôle requis).
- **Séparation des canaux** : Web et Telegram utilisent le même cœur métier sécurisé.

---

## 10. Interface utilisateur (captures)

Les captures ci-dessous illustrent les principaux écrans de la version livrée.

### 10.1 Authentification
![Connexion](docs/screenshots/01-login.png)

### 10.2 Espace client
![Vue d'ensemble client](docs/screenshots/02-client-overview.png)
![Nouvelle demande de crédit](docs/screenshots/03-new-request-wizard.png)
![Liste des demandes](docs/screenshots/04-my-requests.png)
![Détail d'une demande](docs/screenshots/05-request-detail.png)

### 10.3 Canal Telegram / Sandbox
![Canal Telegram](docs/screenshots/06-telegram-channel.png)
![Saisie dans le sandbox Telegram](docs/screenshots/06b-telegram-composer.png)
![Confirmation avant soumission](docs/screenshots/06c-telegram-awaiting-confirm.png)

### 10.4 Notifications
![Notifications client](docs/screenshots/07-notifications.png)

### 10.5 Espace conseiller
![Tableau de bord conseiller](docs/screenshots/08-advisor-desk.png)
![Modal de décision](docs/screenshots/09-decision-modal.png)
![Chronologie des événements](docs/screenshots/10-timeline-drawer.png)
![Registre des événements](docs/screenshots/11-event-ledger.png)

---

## 11. Limites et perspectives

### 11.1 Limites actuelles
- Le mode Telegram réel nécessite un token BotFather.
- Les captures peuvent dépendre de l’état des données de démonstration.
- Le projet est orienté démonstration académique (environnement local Docker).

### 11.2 Perspectives d’amélioration
- Ajout de tests E2E automatisés frontend.
- Observabilité renforcée (traces distribuées, métriques métier).
- Gestion de profils/environnements plus avancée (CI/CD, secrets, déploiement cloud).

---

## 12. Conclusion

Ce projet met en œuvre une solution e-banking cohérente et complète, combinant microservices, sécurité OIDC, événementiel Kafka et interface Angular moderne. Il répond aux objectifs fonctionnels et techniques attendus tout en proposant une base extensible pour des évolutions futures.