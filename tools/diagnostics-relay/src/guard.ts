// The diagnostics codes, in the Durable Object named [CODES_NAME]. A code only ties one viewer's device to a
// troubleshooting session: six digits, made by the owner, valid 10 minutes, once. The one limit is on traffic: so many
// code entries an hour, right or wrong, from everyone. No Cloudflare import: the tests run it in Node.
import type { Storage } from "./store.ts";

/** A code lives this long after it is made. */
export const CODE_MS = 10 * 60 * 1000;
/** Code entries the relay takes in an hour, right or wrong, from everyone; past them, 429 until the hour is over. */
export const MAX_CLAIMS_PER_HOUR = 20;
const HOUR_MS = 60 * 60 * 1000;
const CLAIMS = "claims";
/** Sessions the relay opens in an hour without a code, from the player's "Report a playback problem"; past them, 429. */
export const MAX_REPORTS_PER_HOUR = 20;
const REPORTS = "reports";

/** The Durable Object's own name; never a valid session id. */
export const CODES_NAME = "~codes";

export type ClaimVerdict = "ok" | "bad-code" | "too-many";

interface Claims {
  start: number;
  count: number;
}

export class CodeBook {
  private readonly storage: Storage;

  constructor(storage: Storage) {
    this.storage = storage;
  }

  /** A new code, valid [CODE_MS]. */
  async create(now: number, random: () => number = secureDigits): Promise<{ code: string; expiresAt: number }> {
    let code: string;
    do code = String(random() % 1_000_000).padStart(6, "0");
    while (((await this.storage.get<number>(`code:${code}`)) ?? 0) > now);
    const expiresAt = now + CODE_MS;
    await this.storage.put({ [`code:${code}`]: expiresAt });
    await this.arm(now);
    return { code, expiresAt };
  }

  /** [code]: `ok` once for a live code (used up), `bad-code` for a wrong, used or expired one, `too-many` past the hour's entries. */
  async claim(code: string, now: number): Promise<ClaimVerdict> {
    const saved = await this.storage.get<Claims>(CLAIMS);
    const claims = saved && now - saved.start < HOUR_MS ? saved : { start: now, count: 0 };
    if (claims.count >= MAX_CLAIMS_PER_HOUR) return "too-many";
    const next: Claims = { start: claims.start, count: claims.count + 1 };
    await this.storage.put({ [CLAIMS]: next });
    const key = `code:${code}`;
    const expiresAt = /^\d{6}$/.test(code) ? await this.storage.get<number>(key) : undefined;
    if (expiresAt === undefined || expiresAt <= now) return "bad-code";
    await this.storage.delete([key]);
    return "ok";
  }

  /** Whether a session may be opened without a code: so many an hour, from everyone. */
  async report(now: number): Promise<boolean> {
    const saved = await this.storage.get<Claims>(REPORTS);
    const reports = saved && now - saved.start < HOUR_MS ? saved : { start: now, count: 0 };
    if (reports.count >= MAX_REPORTS_PER_HOUR) return false;
    await this.storage.put({ [REPORTS]: { start: reports.start, count: reports.count + 1 } });
    return true;
  }

  private async arm(now: number): Promise<void> {
    if ((await this.storage.getAlarm()) == null) await this.storage.setAlarm(now + CODE_MS);
  }

  /** While a code is kept: the expired ones go. */
  async sweep(now: number): Promise<void> {
    const codes = [...(await this.storage.list<number>({ prefix: "code:" }))];
    const gone = codes.filter(([, at]) => at <= now).map(([key]) => key);
    if (gone.length) await this.storage.delete(gone);
    if (gone.length < codes.length) await this.storage.setAlarm(now + CODE_MS);
  }
}

/** Random digits. */
function secureDigits(): number {
  const value = new Uint32Array(1);
  crypto.getRandomValues(value);
  return value[0];
}
