// Routing and keys of the relay. No Cloudflare import: the tests run it in Node with a fake namespace.
import { CODES_NAME, type ClaimVerdict } from "./guard.ts";
import { INDEX_NAME, MAX_READ, type AppendResult, type SessionSummary, type StoredEvent } from "./store.ts";
import { VIEWER } from "./viewer.ts";

/** Most bytes in one POST. */
export const MAX_BODY_BYTES = 64 * 1024;
/** Most events in one POST. */
export const MAX_BATCH_EVENTS = 200;
/** Most bytes of one event. */
export const MAX_EVENT_BYTES = 4 * 1024;
/** A session id, made here when a code is claimed: 6 to 12 letters and digits. */
export const SESSION = /^[A-Za-z0-9]{6,12}$/;
/** The header that carries a session's token. */
export const TOKEN_HEADER = "x-ondo-diag-token";

/** What the relay's Durable Objects answer (RPC): a session's, the index's and the codes'. */
export interface SessionStub {
  open(token: string, now: number): Promise<boolean>;
  append(events: Record<string, unknown>[], size: number, now: number, token: string): Promise<AppendResult>;
  read(after: number, limit: number): Promise<{ events: StoredEvent[]; last: number; more: boolean }>;
  add(session: string, now: number, report: boolean): Promise<void>;
  touch(summary: SessionSummary, now: number): Promise<void>;
  list(now: number): Promise<SessionSummary[]>;
  createCode(now: number): Promise<{ code: string; expiresAt: number }>;
  claimCode(code: string, now: number): Promise<ClaimVerdict>;
  claimReport(now: number): Promise<boolean>;
}

export interface Namespace {
  idFromName(name: string): unknown;
  get(id: unknown): SessionStub;
}

export interface Env {
  DIAG: Namespace;
  /** The owner's key: makes codes and reads sessions. */
  READ_KEY?: string;
}

/**
 * Why a request was refused, in the `x-ondo-diag-reason` header, for the app: `bad-code` (wrong, used or expired),
 * `too-many` (the hour's code entries, or its reports, are spent), `too-large` (that request only: the app drops it and goes on),
 * `session-full` and `token` (the session ends).
 */
export const REASON_HEADER = "x-ondo-diag-reason";

const json = (status: number, body: unknown, headers: Record<string, string> = {}) =>
  new Response(JSON.stringify(body), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", ...headers },
  });

const error = (status: number, message: string, reason?: string) =>
  json(status, { error: message, ...(reason ? { reason } : {}) }, reason ? { [REASON_HEADER]: reason } : {});

/** A random key of this isolate: both sides of a comparison are HMACs under it, of a fixed length. */
let hmacKey: Promise<CryptoKey> | undefined;
const mac = async (text: string) => {
  hmacKey ??= crypto.subtle.generateKey({ name: "HMAC", hash: "SHA-256" }, false, ["sign"]) as Promise<CryptoKey>;
  return new Uint8Array(await crypto.subtle.sign("HMAC", await hmacKey, new TextEncoder().encode(text)));
};

/** Equal keys, in a time that tells nothing of them: their HMACs (32 bytes each) compared whole. */
export async function sameKey(given: string | null | undefined, expected: string | undefined): Promise<boolean> {
  if (!given || !expected) return false;
  const [a, b] = await Promise.all([mac(given), mac(expected)]);
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
  return diff === 0;
}

const hex = (bytes: Uint8Array) => [...bytes].map((b) => b.toString(16).padStart(2, "0")).join("");

/** SHA-256, hex: what is kept of a token. */
export const sha256 = async (text: string) =>
  hex(new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text))));

/** Letters and digits that cannot be read one for another on a TV (no 0/O, 1/I/L). */
const ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

const newSession = () => {
  const bytes = crypto.getRandomValues(new Uint8Array(8));
  return [...bytes].map((b) => ALPHABET[b % ALPHABET.length]).join("");
};

const newToken = () => hex(crypto.getRandomValues(new Uint8Array(32)));

const bearer = (request: Request) => {
  const header = request.headers.get("authorization") ?? "";
  return header.toLowerCase().startsWith("bearer ") ? header.slice(7).trim() : null;
};

const stub = (env: Env, name: string) => env.DIAG.get(env.DIAG.idFromName(name));

/** A new session, listed; its token is given once, here. */
async function opened(env: Env, now: number, report: boolean): Promise<Response> {
  const token = newToken();
  const hashed = await sha256(token);
  let session = newSession();
  while (!(await stub(env, session).open(hashed, now))) session = newSession();
  await stub(env, INDEX_NAME).add(session, now, report);
  return json(200, { session, token });
}

export async function handle(request: Request, env: Env, now: number = Date.now()): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  const method = request.method;

  if (path === "/" && (method === "GET" || method === "HEAD")) {
    return new Response(method === "HEAD" ? null : VIEWER, {
      headers: {
        "content-type": "text/html; charset=utf-8",
        "cache-control": "no-store",
        "content-security-policy":
          "default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
        "referrer-policy": "no-referrer",
        "x-content-type-options": "nosniff",
      },
    });
  }

  if (!env.READ_KEY) return error(503, "relay not configured: set READ_KEY");

  // The owner makes a code for one viewer: it works once, for 10 minutes.
  if (path === "/v1/codes") {
    if (method !== "POST") return error(405, "method not allowed");
    if (!(await sameKey(bearer(request), env.READ_KEY))) return error(401, "key refused");
    const made = await stub(env, CODES_NAME).createCode(now);
    return json(201, { code: made.code, expiresAt: new Date(made.expiresAt).toISOString() });
  }

  // The viewer's device trades the code for a session and its token.
  if (path === "/v1/claim") {
    if (method !== "POST") return error(405, "method not allowed");
    let code = "";
    try {
      const parsed = JSON.parse(await request.text()) as { code?: unknown };
      if (typeof parsed?.code === "string") code = parsed.code.trim();
    } catch {
      return error(400, "not JSON");
    }
    const verdict = await stub(env, CODES_NAME).claimCode(code, now);
    if (verdict === "too-many") return error(429, "too many code entries this hour: try again later", "too-many");
    if (verdict !== "ok") return error(401, "wrong, used or expired code", "bad-code");
    return opened(env, now, false);
  }

  // The player's "Report a playback problem": a session without a code, so many an hour.
  if (path === "/v1/report") {
    if (method !== "POST") return error(405, "method not allowed");
    if (!(await stub(env, CODES_NAME).claimReport(now))) return error(429, "too many reports this hour: try again later", "too-many");
    return opened(env, now, true);
  }

  if (path === "/v1/sessions") {
    if (method !== "GET") return error(405, "method not allowed");
    if (!(await sameKey(bearer(request), env.READ_KEY))) return error(401, "key refused");
    return json(200, { sessions: await stub(env, INDEX_NAME).list(now) });
  }

  const match = /^\/v1\/([^/]+)\/events$/.exec(path);
  if (!match) return error(404, "not found");
  const session = match[1];
  if (!SESSION.test(session)) return error(400, "bad session id");

  if (method === "POST") {
    const token = request.headers.get(TOKEN_HEADER);
    if (!token) return error(401, "no session token", "token");
    const declared = Number(request.headers.get("content-length") ?? "0");
    if (declared > MAX_BODY_BYTES) return error(413, "request too large", "too-large");
    const body = await request.arrayBuffer();
    if (body.byteLength > MAX_BODY_BYTES) return error(413, "request too large", "too-large");
    let parsed: unknown;
    try {
      parsed = JSON.parse(new TextDecoder().decode(body));
    } catch {
      return error(400, "not JSON");
    }
    const events = (parsed as { events?: unknown })?.events;
    if (!Array.isArray(events) || events.length === 0) return error(400, "no events");
    if (events.length > MAX_BATCH_EVENTS) return error(413, "too many events in one request", "too-large");
    for (const event of events) {
      if (typeof event !== "object" || event === null || Array.isArray(event)) return error(400, "an event is not an object");
      const type = (event as { type?: unknown }).type;
      if (typeof type !== "string" || type.length === 0 || type.length > 64) return error(400, "an event has no type");
      if (JSON.stringify(event).length > MAX_EVENT_BYTES) return error(413, "an event is too large", "too-large");
    }
    // The token is this session's own: another session's writes nothing.
    const result = await stub(env, session).append(events as Record<string, unknown>[], body.byteLength, now, await sha256(token));
    if (!result.ok && result.reason === "token") return error(401, "token refused", "token");
    if (!result.ok) return error(429, "session full", "session-full");
    if (result.touchIndex) {
      const { createdAt, lastAt, events: count, bytes } = result.meta;
      await stub(env, INDEX_NAME).touch({ session, createdAt, lastAt, events: count, bytes }, now);
    }
    return json(200, { first: result.first, last: result.last });
  }

  if (method === "GET") {
    if (!(await sameKey(bearer(request), env.READ_KEY))) return error(401, "key refused");
    const after = Math.max(0, Math.floor(Number(url.searchParams.get("after") ?? "0")) || 0);
    const limit = Math.floor(Number(url.searchParams.get("limit") ?? `${MAX_READ}`)) || MAX_READ;
    const page = await stub(env, session).read(after, limit);
    return json(200, { session, ...page });
  }

  return error(405, "method not allowed");
}
