# Relais du diagnostic en direct

*[English version](README.md)*

Le relais de diagnostic d'Ondo : un petit Cloudflare Worker qui reçoit le diagnostic en direct des builds
qui l'ont, un build Android fait exprès pour le test interne et l'édition TestFlight interne d'Apple
([docs/DIAGNOSTICS.fr.md](../../docs/DIAGNOSTICS.fr.md)), et le rend à qui détient la clé de lecture. Ces builds
contiennent son adresse (prise de `ONDO_DIAGNOSTICS_RELAY` au moment du build) ; aucun autre ne l'a. Un Durable Object par session (stockage SQLite,
disponible dans l'offre gratuite de Workers) ; aucun identifiant de compte, d'espace de noms ni aucune clé dans ce
dossier.

## Comment une session commence

1. Le propriétaire crée un code avec `code.sh` (ou `POST /v1/codes` avec la clé de lecture) : **six chiffres, valable
   10 minutes, une fois**.
2. L'utilisateur active Réglages → Diagnostic → Diagnostic en direct et le saisit.
3. L'app l'échange (`POST /v1/claim`) contre un identifiant de session et un long jeton aléatoire, qu'elle garde en
   mémoire seulement. Le relais ne garde que le SHA-256 du jeton. Le code de session s'affiche sur l'écran de
   l'utilisateur.
4. L'app envoie ses lots avec le jeton dans `X-Ondo-Diag-Token` ; un jeton n'écrit que dans sa propre session.
5. La session s'arrête quand l'utilisateur la désactive ou qu'Ondo quitte l'écran ; une nouvelle session demande un
   nouveau code.

« Signaler un problème de lecture », dans le lecteur Android, en ouvre une sans code (`POST /v1/report`) : la même session,
marquée `report` dans la liste. Le relais en ouvre **20 par heure** au plus (`MAX_REPORTS_PER_HOUR` dans `src/guard.ts`), puis
répond 429 `too-many` ; l'app redemande plus tard.

Un code ne fait que lier l'appareil d'un utilisateur à une session de dépannage, d'où sa seule limite, sur le
trafic : le relais prend **20 saisies de code par heure** au total, justes ou fausses (`MAX_CLAIMS_PER_HOUR` dans
`src/guard.ts`) ; au-delà il répond 429 `too-many` jusqu'à la fin de l'heure.

## Points d'accès

| Requête | Clé | Réponse |
|---|---|---|
| `POST /v1/codes` | `Authorization: Bearer <READ_KEY>` | 201 `{"code": "123456", "expiresAt": "…"}` |
| `POST /v1/claim` avec `{"code": "123456"}` | aucune | 200 `{"session", "token"}` ; 401 `bad-code` (faux, déjà utilisé ou expiré) ; 429 `too-many` |
| `POST /v1/report` (son corps n'est pas lu) | aucune | 200 `{"session", "token"}` ; 429 `too-many` |
| `POST /v1/<session>/events` | `X-Ondo-Diag-Token: <jeton>` | `{"first": n, "last": m}` ; 401 `token` ; 413 `too-large` au-delà de 200 événements, 64 Kio par requête ou 4 Kio par événement ; 429 `session-full` au-delà de 8 Mio par session |
| `GET /v1/<session>/events?after=<seq>&limit=<n>` | `Authorization: Bearer <READ_KEY>` | `{"session", "events": [...], "last", "more"}`, 1 000 événements au plus |
| `GET /v1/sessions` | `Authorization: Bearer <READ_KEY>` | les sessions des dernières 24 heures ; `"report": true` pour celle ouverte sans code |
| `GET /` | aucune (la page demande la clé de lecture) | une petite page qui suit une session |

Une requête refusée dit pourquoi dans son en-tête `X-Ondo-Diag-Reason` (et un champ `reason`). L'app abandonne une
requête `too-large` et continue ; elle arrête la session sur `session-full` ou `token`. Les données d'une session sont
effacées 24 heures après son début. Tant que la clé de lecture n'est pas définie, tous les points d'accès sauf `/`
répondent 503.

## Déployer

1. Créez un jeton d'API Cloudflare (My Profile → API Tokens → Create Token) à partir du modèle **Edit Cloudflare
   Workers**. Gardez-le hors de ce dépôt.
2. Déployez, depuis ce dossier (Node.js 22 ou plus récent) :

   ```sh
   cd tools/diagnostics-relay
   npm install
   export CLOUDFLARE_API_TOKEN=<le jeton>
   # Avec plusieurs comptes sur le jeton, aussi : export CLOUDFLARE_ACCOUNT_ID=<l'identifiant du compte>
   npx wrangler@4 deploy
   ```

   Wrangler affiche l'adresse, `https://ondo-diagnostics-relay.<votre-sous-domaine>.workers.dev`. Enregistrez-la
   dans le secret GitHub `ONDO_DIAGNOSTICS_RELAY`, jamais dans un fichier de ce dépôt : ces builds l'y prennent.
3. Définissez la clé de lecture (la commande demande la valeur ; prenez-en une longue et aléatoire, par exemple
   `openssl rand -hex 24`) :

   ```sh
   npx wrangler@4 secret put READ_KEY
   ```

4. Vérifiez : `ONDO_RELAY=https://<relais> ONDO_READ_KEY=<READ_KEY> ./code.sh` affiche un code.

## Suivre une session

```sh
export ONDO_RELAY=https://ondo-diagnostics-relay.<votre-sous-domaine>.workers.dev ONDO_READ_KEY=<READ_KEY>
./code.sh                                  # Code 123456, valid until 2026-12-30T21:10:00.000Z (once)
# L'utilisateur saisit 123456 ; son écran affiche le code de session, par exemple ABCD2345.
ONDO_SESSION=ABCD2345 ./tail.sh            # les événements ligne par ligne, toutes les 2 secondes
```

`code.sh` et `tail.sh` demandent `curl` et `jq` ; ils passent la clé à curl par son entrée standard, jamais par sa
ligne de commande. Avec curl seul :

```sh
curl -s -H "Authorization: Bearer $ONDO_READ_KEY" "$ONDO_RELAY/v1/sessions"
curl -s -H "Authorization: Bearer $ONDO_READ_KEY" "$ONDO_RELAY/v1/ABCD2345/events?after=0"
```

Ou ouvrez l'adresse du relais dans un navigateur, saisissez le code de session et la clé de lecture, puis Tail.

## Tests

```sh
npm install
npx vitest run
```

Ils couvrent les codes, les jetons, les limites et l'expiration, sur un stockage en mémoire.
`npx wrangler@4 deploy --dry-run` vérifie que le Worker s'assemble.

## Coûts

Un téléviseur envoie un lot toutes les 2 secondes : environ 1 800 requêtes au Worker et autant d'écritures dans le
Durable Object par heure, bien en deçà des limites quotidiennes de l'offre gratuite pour quelques sessions. KV n'est
pas utilisé : son offre gratuite permet 1 000 écritures par jour. Les signalements ne peuvent pas remplir le stockage : 20 par
heure de 8 Mio, effacés après 24 heures, font 3,8 Go au pire, sous les 5 Go de l'offre.
