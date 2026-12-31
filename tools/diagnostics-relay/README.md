# Live diagnostics relay

*[Version française](README.fr.md)*

Ondo's diagnostics relay: a small Cloudflare Worker that receives the live diagnostics of the builds that
have them, an Android build made on purpose for internal testing and Apple's internal TestFlight edition
([docs/DIAGNOSTICS.md](../../docs/DIAGNOSTICS.md)), and serves them to whoever holds the read key. Those builds have its
address built in, from `ONDO_DIAGNOSTICS_RELAY` at build time; no other build does. One Durable Object per session (SQLite
storage, available on Workers' free plan); no account id, namespace id or key is in this folder.

## How a session starts

1. The owner makes a code with `code.sh` (or `POST /v1/codes` with the read key): **six digits, valid 10 minutes,
   once**.
2. The viewer turns on Settings → Diagnostics → Live diagnostics and types it.
3. The app trades it (`POST /v1/claim`) for a session id and a long random token, which it keeps in memory only. The
   relay keeps only the token's SHA-256. The session code shows on the viewer's screen.
4. The app sends its batches with the token in `X-Ondo-Diag-Token`; a token writes only its own session.
5. The session ends when the viewer turns it off or Ondo leaves the screen; a new session needs a new code.

The Android player's "Report a playback problem" opens one without a code (`POST /v1/report`): the same session, marked
`report` in the list. The relay opens **20 of them an hour** at most (`MAX_REPORTS_PER_HOUR` in `src/guard.ts`), then answers
429 `too-many`; the app asks again later.

A code only ties one viewer's device to a troubleshooting session, so its one limit is on traffic: the relay takes
**20 code entries an hour** from everyone, right or wrong (`MAX_CLAIMS_PER_HOUR` in `src/guard.ts`); past that it
answers 429 `too-many` until the hour is over.

## Endpoints

| Request | Key | Answer |
|---|---|---|
| `POST /v1/codes` | `Authorization: Bearer <READ_KEY>` | 201 `{"code": "123456", "expiresAt": "…"}` |
| `POST /v1/claim` with `{"code": "123456"}` | none | 200 `{"session", "token"}`; 401 `bad-code` (wrong, used or expired); 429 `too-many` |
| `POST /v1/report` (its body is not read) | none | 200 `{"session", "token"}`; 429 `too-many` |
| `POST /v1/<session>/events` | `X-Ondo-Diag-Token: <token>` | `{"first": n, "last": m}`; 401 `token`; 413 `too-large` past 200 events, 64 KiB a request or 4 KiB an event; 429 `session-full` past 8 MiB a session |
| `GET /v1/<session>/events?after=<seq>&limit=<n>` | `Authorization: Bearer <READ_KEY>` | `{"session", "events": [...], "last", "more"}`, 1,000 events at most |
| `GET /v1/sessions` | `Authorization: Bearer <READ_KEY>` | the sessions of the last 24 hours; `"report": true` for one opened without a code |
| `GET /` | none (the page asks for the read key) | a small page that tails a session |

A refused request says why in its `X-Ondo-Diag-Reason` header (and a `reason` field). The app drops a `too-large`
request and goes on; it ends the session on `session-full` or `token`. A session's data is deleted 24 hours after it
started. Without the read key set, every endpoint but `/` answers 503.

## Deploy

1. Create a Cloudflare API token (My Profile → API Tokens → Create Token) from the **Edit Cloudflare Workers**
   template. Keep it out of this repository.
2. Deploy, from this folder (Node.js 22 or later):

   ```sh
   cd tools/diagnostics-relay
   npm install
   export CLOUDFLARE_API_TOKEN=<the token>
   # With several accounts on the token, also: export CLOUDFLARE_ACCOUNT_ID=<the account id>
   npx wrangler@4 deploy
   ```

   Wrangler prints the address, `https://ondo-diagnostics-relay.<your-subdomain>.workers.dev`. Save it in
   the GitHub secret `ONDO_DIAGNOSTICS_RELAY`, never in a file of this repository: those builds take it from there.
3. Set the read key (the command asks for the value; use a long random one, e.g. `openssl rand -hex 24`):

   ```sh
   npx wrangler@4 secret put READ_KEY
   ```

4. Check: `ONDO_RELAY=https://<relay> ONDO_READ_KEY=<READ_KEY> ./code.sh` prints a code.

## Follow a session

```sh
export ONDO_RELAY=https://ondo-diagnostics-relay.<your-subdomain>.workers.dev ONDO_READ_KEY=<READ_KEY>
./code.sh                                  # Code 123456, valid until 2026-12-30T21:10:00.000Z (once)
# The viewer types 123456; their screen shows the session code, e.g. ABCD2345.
ONDO_SESSION=ABCD2345 ./tail.sh            # the events as lines, every 2 seconds
```

`code.sh` and `tail.sh` need `curl` and `jq`; they pass the key to curl on its standard input, never on its command
line. With curl alone:

```sh
curl -s -H "Authorization: Bearer $ONDO_READ_KEY" "$ONDO_RELAY/v1/sessions"
curl -s -H "Authorization: Bearer $ONDO_READ_KEY" "$ONDO_RELAY/v1/ABCD2345/events?after=0"
```

Or open the relay's address in a browser, type the session code and the read key, and Tail.

## Tests

```sh
npm install
npx vitest run
```

They cover the codes, the tokens, the limits and the expiry, on an in-memory storage.
`npx wrangler@4 deploy --dry-run` checks that the Worker bundles.

## Costs

A TV sends a batch every 2 seconds: about 1,800 requests to the Worker and as many writes to the Durable Object an
hour, well inside the free plan's daily limits for a few sessions. KV is not used: its free plan allows 1,000 writes a
day. Reports cannot fill the storage: 20 an hour of 8 MiB, deleted after 24 hours, are 3.8 GB at worst, under the plan's 5 GB.
