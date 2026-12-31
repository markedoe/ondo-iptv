// The Worker and its Durable Object. A Durable Object (SQLite storage, on the free plan) rather than KV: KV's free
// plan allows 1,000 writes a day, and one TV sends a batch every 2 seconds.
import { DurableObject } from "cloudflare:workers";
import { CodeBook } from "./guard.ts";
import { handle, type Env } from "./relay.ts";
import { SessionIndex, SessionStore, type SessionSummary } from "./store.ts";

/** One instance per session (named by its id), one named `~index` (recent sessions), one named `~codes`. */
export class DiagnosticsSession extends DurableObject<Env> {
  private readonly store = new SessionStore(this.ctx.storage);
  private readonly index = new SessionIndex(this.ctx.storage);
  private readonly codes = new CodeBook(this.ctx.storage);

  async open(token: string, now: number) {
    return this.store.open(token, now);
  }

  async append(events: Record<string, unknown>[], size: number, now: number, token: string) {
    return this.store.append(events, size, now, token);
  }

  async read(after: number, limit: number) {
    return this.store.read(after, limit);
  }

  async add(session: string, now: number, report: boolean) {
    return this.index.add(session, now, report);
  }

  async touch(summary: SessionSummary, now: number) {
    return this.index.touch(summary, now);
  }

  async list(now: number) {
    return this.index.list(now);
  }

  async createCode(now: number) {
    return this.codes.create(now);
  }

  async claimCode(code: string, now: number) {
    return this.codes.claim(code, now);
  }

  async claimReport(now: number) {
    return this.codes.report(now);
  }

  async alarm() {
    // A session's alarm is its 24 hours; the index and the codes sweep what is over.
    const now = Date.now();
    if ((await this.ctx.storage.get("meta")) !== undefined) return this.store.expire();
    await this.index.sweep(now);
    await this.codes.sweep(now);
  }
}

export default {
  fetch(request: Request, env: Env): Promise<Response> {
    return handle(request, env);
  },
};
