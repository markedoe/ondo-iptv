// What one session keeps, and the index of recent sessions, over a Durable Object's storage. No Cloudflare import
// here: the tests run this file in Node with an in-memory storage.

/** The part of a Durable Object's storage this relay uses (`ctx.storage`). */
export interface Storage {
  get<T>(key: string): Promise<T | undefined>;
  put(entries: Record<string, unknown>): Promise<void>;
  delete(keys: string[]): Promise<number>;
  list<T>(options: { prefix?: string; start?: string; limit?: number }): Promise<Map<string, T>>;
  deleteAll(): Promise<void>;
  setAlarm(scheduledTime: number): Promise<void>;
  getAlarm(): Promise<number | null>;
}

/** Data lives 24 hours after the session's first batch, then it is deleted whole. */
export const RETENTION_MS = 24 * 60 * 60 * 1000;
/** Most bytes of events one session keeps; past it, 429. */
export const MAX_SESSION_BYTES = 8 * 1024 * 1024;
/** Most events one session keeps; past it, 429. */
export const MAX_SESSION_EVENTS = 200_000;
/** Most events one read returns. */
export const MAX_READ = 1000;
/** The index hears from a session at most this often. */
export const INDEX_TOUCH_MS = 30_000;

export interface Meta {
  createdAt: number;
  lastAt: number;
  nextSeq: number;
  events: number;
  bytes: number;
  indexedAt: number;
  /** SHA-256 of the session's token, hex. */
  token: string;
}

export type AppendResult =
  | { ok: true; first: number; last: number; touchIndex: boolean; meta: Meta }
  | { ok: false; reason: "full" | "token" };

export interface StoredEvent {
  seq: number;
  rx: number;
  [field: string]: unknown;
}

export interface SessionSummary {
  session: string;
  createdAt: number;
  lastAt: number;
  events: number;
  bytes: number;
  /** Opened by the player's report button, without a code. */
  report?: true;
}

const META = "meta";
const pad = (n: number) => n.toString().padStart(12, "0");

/** One session: its batches under `b:<last seq>`, so a read after a seq lists from there. */
export class SessionStore {
  private readonly storage: Storage;

  constructor(storage: Storage) {
    this.storage = storage;
  }

  /** A new session for the token hashed as [token] (a claimed code); false when the id is taken already. */
  async open(token: string, now: number): Promise<boolean> {
    if (await this.storage.get<Meta>(META)) return false;
    const meta: Meta = { createdAt: now, lastAt: now, nextSeq: 1, events: 0, bytes: 0, indexedAt: now, token };
    await this.storage.put({ [META]: meta });
    await this.storage.setAlarm(now + RETENTION_MS);
    return true;
  }

  /** Keeps [events] sent with the token hashed as [token]: this session's own, still valid. */
  async append(events: Record<string, unknown>[], size: number, now: number, token: string): Promise<AppendResult> {
    const meta = await this.storage.get<Meta>(META);
    if (!meta || !sameHex(meta.token, token)) return { ok: false, reason: "token" };
    if (meta.bytes + size > MAX_SESSION_BYTES || meta.events + events.length > MAX_SESSION_EVENTS) {
      return { ok: false, reason: "full" };
    }
    const first = meta.nextSeq;
    const stored: StoredEvent[] = events.map((event, index) => ({ ...event, seq: first + index, rx: now }));
    const last = first + stored.length - 1;
    meta.nextSeq = last + 1;
    meta.events += stored.length;
    meta.bytes += size;
    meta.lastAt = now;
    const touchIndex = now - meta.indexedAt >= INDEX_TOUCH_MS;
    if (touchIndex) meta.indexedAt = now;
    await this.storage.put({ [`b:${pad(last)}`]: stored, [META]: meta });
    return { ok: true, first, last, touchIndex, meta };
  }

  async read(after: number, limit: number): Promise<{ events: StoredEvent[]; last: number; more: boolean }> {
    const wanted = Math.max(1, Math.min(limit, MAX_READ));
    const batches = await this.storage.list<StoredEvent[]>({ prefix: "b:", start: `b:${pad(after + 1)}` });
    const events: StoredEvent[] = [];
    let more = false;
    for (const batch of batches.values()) {
      for (const event of batch) {
        if (event.seq <= after) continue;
        if (events.length >= wanted) {
          more = true;
          break;
        }
        events.push(event);
      }
      if (more) break;
    }
    return { events, last: events.length ? events[events.length - 1].seq : after, more };
  }

  /** The alarm set at the first batch: everything goes. */
  async expire(): Promise<void> {
    await this.storage.deleteAll();
  }
}

/** The recent sessions, in the Durable Object named [INDEX_NAME]. */
export class SessionIndex {
  private readonly storage: Storage;

  constructor(storage: Storage) {
    this.storage = storage;
  }

  /** A new session, listed for 24 hours. */
  async add(session: string, now: number, report = false): Promise<void> {
    const summary: SessionSummary = { session, createdAt: now, lastAt: now, events: 0, bytes: 0, ...(report ? { report: true } : {}) };
    await this.storage.put({ [`s:${session}`]: summary });
    if ((await this.storage.getAlarm()) == null) await this.storage.setAlarm(now + 60 * 60 * 1000);
  }

  /** A listed session's counts; one no longer listed (its 24 hours are over) is not added again. */
  async touch(summary: SessionSummary, now: number): Promise<void> {
    const key = `s:${summary.session}`;
    const listed = await this.storage.get<SessionSummary>(key);
    if (!listed || now - listed.createdAt >= RETENTION_MS) return;
    await this.storage.put({ [key]: { ...listed, ...summary, createdAt: listed.createdAt } });
  }

  async list(now: number): Promise<SessionSummary[]> {
    const all = await this.storage.list<SessionSummary>({ prefix: "s:" });
    const live: SessionSummary[] = [];
    const gone: string[] = [];
    for (const [key, summary] of all) {
      if (now - summary.createdAt >= RETENTION_MS) gone.push(key);
      else live.push(summary);
    }
    if (gone.length) await this.storage.delete(gone);
    return live.sort((a, b) => b.lastAt - a.lastAt);
  }

  /** Hourly while any session is listed: the expired ones go. */
  async sweep(now: number): Promise<void> {
    const left = await this.list(now);
    if (left.length) await this.storage.setAlarm(now + 60 * 60 * 1000);
  }
}

/** The index's own Durable Object name; never a valid session id (sessions are letters and digits only). */
export const INDEX_NAME = "~index";

/** Equal hex strings of the same length, compared whole. */
function sameHex(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

/** An in-memory [Storage], for the tests. */
export class MemoryStorage implements Storage {
  readonly data = new Map<string, unknown>();
  alarm: number | null = null;

  async get<T>(key: string): Promise<T | undefined> {
    const value = this.data.get(key);
    return value === undefined ? undefined : (structuredClone(value) as T);
  }

  async put(entries: Record<string, unknown>): Promise<void> {
    for (const [key, value] of Object.entries(entries)) this.data.set(key, structuredClone(value));
  }

  async delete(keys: string[]): Promise<number> {
    let count = 0;
    for (const key of keys) if (this.data.delete(key)) count++;
    return count;
  }

  async list<T>(options: { prefix?: string; start?: string; limit?: number }): Promise<Map<string, T>> {
    const keys = [...this.data.keys()].sort().filter((key) =>
      (!options.prefix || key.startsWith(options.prefix)) && (!options.start || key >= options.start));
    const limited = options.limit ? keys.slice(0, options.limit) : keys;
    return new Map(limited.map((key) => [key, structuredClone(this.data.get(key)) as T]));
  }

  async deleteAll(): Promise<void> {
    this.data.clear();
  }

  async setAlarm(scheduledTime: number): Promise<void> {
    this.alarm = scheduledTime;
  }

  async getAlarm(): Promise<number | null> {
    return this.alarm;
  }
}
