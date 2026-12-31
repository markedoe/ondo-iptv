import { describe, expect, it } from "vitest";
import { CODE_MS, CodeBook, MAX_CLAIMS_PER_HOUR, MAX_REPORTS_PER_HOUR } from "../src/guard.ts";
import { handle, MAX_BATCH_EVENTS, MAX_BODY_BYTES, REASON_HEADER, sameKey, TOKEN_HEADER, type Env, type Namespace, type SessionStub } from "../src/relay.ts";
import { INDEX_NAME, MAX_SESSION_BYTES, MemoryStorage, RETENTION_MS, SessionIndex, SessionStore } from "../src/store.ts";

const READ = "read-test-value";
const BASE = "https://relay.example.com";

/** A Durable Object namespace in memory: one storage per name, as Cloudflare keeps one object per name. */
function namespace() {
  const storages = new Map<string, MemoryStorage>();
  const ns: Namespace & { storages: Map<string, MemoryStorage> } = {
    storages,
    idFromName: (name: string) => name,
    get(id: unknown): SessionStub {
      const name = id as string;
      if (!storages.has(name)) storages.set(name, new MemoryStorage());
      const storage = storages.get(name)!;
      const store = new SessionStore(storage);
      const index = new SessionIndex(storage);
      const codes = new CodeBook(storage);
      return {
        open: (token, now) => store.open(token, now),
        append: (events, size, now, token) => store.append(events, size, now, token),
        read: (after, limit) => store.read(after, limit),
        add: (session, now, report) => index.add(session, now, report),
        touch: (summary, now) => index.touch(summary, now),
        list: (now) => index.list(now),
        createCode: (now) => codes.create(now),
        claimCode: (code, now) => codes.claim(code, now),
        claimReport: (now) => codes.report(now),
      };
    },
  };
  return ns;
}

function env(): Env & { DIAG: ReturnType<typeof namespace> } {
  return { DIAG: namespace(), READ_KEY: READ };
}

const get = (path: string, key: string | null = READ) =>
  new Request(`${BASE}${path}`, { headers: key ? { authorization: `Bearer ${key}` } : {} });

const makeCode = (e: Env, now = 1_000, key: string | null = READ) =>
  handle(new Request(`${BASE}/v1/codes`, { method: "POST", headers: key ? { authorization: `Bearer ${key}` } : {} }), e, now);

const claim = (e: Env, code: unknown, now = 2_000) =>
  handle(new Request(`${BASE}/v1/claim`, {
    method: "POST",
    headers: { "content-type": "application/json" },
    body: JSON.stringify({ code }),
  }), e, now);

const post = (e: Env, session: string, token: string | null, body: unknown, now = 3_000) =>
  handle(new Request(`${BASE}/v1/${session}/events`, {
    method: "POST",
    headers: { "content-type": "application/json", ...(token ? { [TOKEN_HEADER]: token } : {}) },
    body: typeof body === "string" ? body : JSON.stringify(body),
  }), e, now);

const events = (n: number, type = "stats") => ({ events: Array.from({ length: n }, (_, i) => ({ t: i * 1000, type, i })) });

/** A code made and claimed: the session and its token. */
async function started(e: Env, now = 1_000) {
  const { code } = await (await makeCode(e, now)).json();
  const response = await claim(e, code, now + 1);
  expect(response.status).toBe(200);
  return (await response.json()) as { session: string; token: string };
}

describe("keys", () => {
  it("compares keys whole", async () => {
    expect(await sameKey("abc", "abc")).toBe(true);
    expect(await sameKey("abc", "abd")).toBe(false);
    expect(await sameKey("abc", "abcd")).toBe(false);
    expect(await sameKey("", "abc")).toBe(false);
    expect(await sameKey(null, "abc")).toBe(false);
    expect(await sameKey("abc", undefined)).toBe(false);
  });

  it("refuses everything but the viewer until the read key is set", async () => {
    const e: Env = { DIAG: namespace() };
    expect((await makeCode(e)).status).toBe(503);
    expect((await handle(get("/"), e)).status).toBe(200);
  });

  it("needs the read key to make codes and to read", async () => {
    const e = env();
    expect((await makeCode(e, 1_000, null)).status).toBe(401);
    expect((await makeCode(e, 1_000, "wrong")).status).toBe(401);
    expect((await handle(get("/v1/sessions", null), e)).status).toBe(401);
    expect((await handle(get("/v1/ABCD2345/events", "wrong"), e)).status).toBe(401);
    expect((await handle(get("/v1/sessions"), e)).status).toBe(200);
  });
});

describe("codes", () => {
  it("makes a 6-digit code that expires 10 minutes later", async () => {
    const response = await makeCode(env(), 1_000);
    expect(response.status).toBe(201);
    const made = await response.json();
    expect(made.code).toMatch(/^\d{6}$/);
    expect(Date.parse(made.expiresAt)).toBe(1_000 + CODE_MS);
  });

  it("claims a code once, for a session and its token", async () => {
    const e = env();
    const { code } = await (await makeCode(e)).json();
    const first = await claim(e, code);
    expect(first.status).toBe(200);
    const body = await first.json();
    expect(body.session).toMatch(/^[A-Z2-9]{8}$/);
    expect(body.token).toMatch(/^[0-9a-f]{64}$/);
    const again = await claim(e, code, 3_000);
    expect(again.status).toBe(401);
    expect(again.headers.get(REASON_HEADER)).toBe("bad-code");
    // The token is never kept as it is.
    expect(JSON.stringify([...e.DIAG.storages.get(body.session)!.data])).not.toContain(body.token);
  });

  it("refuses an expired or a wrong code", async () => {
    const e = env();
    const { code } = await (await makeCode(e, 1_000)).json();
    expect((await claim(e, code, 1_000 + CODE_MS)).headers.get(REASON_HEADER)).toBe("bad-code");
    for (const wrong of ["12345", "abcdef", 123456, ""]) expect((await claim(e, wrong)).status).toBe(401);
  });

  it("takes 20 code entries an hour, right or wrong, then 429 until the hour is over", async () => {
    const e = env();
    const { code } = await (await makeCode(e, 1_000)).json();
    const wrong = code === "000000" ? "000001" : "000000";
    for (let i = 0; i < MAX_CLAIMS_PER_HOUR; i++) expect((await claim(e, wrong, 2_000 + i)).status).toBe(401);
    const held = await claim(e, code, 3_000);
    expect(held.status).toBe(429);
    expect(held.headers.get(REASON_HEADER)).toBe("too-many");
    const later = await makeCode(e, 2_000 + 60 * 60 * 1000);
    expect((await claim(e, (await later.json()).code, 2_000 + 60 * 60 * 1000)).status).toBe(200);
  });

  it("makes no two live codes alike", async () => {
    const book = new CodeBook(new MemoryStorage());
    const digits = [123456, 123456, 654321];
    expect((await book.create(1_000, () => digits.shift()!)).code).toBe("123456");
    expect((await book.create(1_000, () => digits.shift()!)).code).toBe("654321");
  });
});

describe("sessions", () => {
  it("writes with its token only, into its own session", async () => {
    const e = env();
    const one = await started(e, 1_000);
    const two = await started(e, 1_100);
    expect((await post(e, one.session, one.token, events(2))).status).toBe(200);
    for (const [session, token] of [[one.session, two.token], [two.session, one.token], [one.session, null], [one.session, "f".repeat(64)]] as const) {
      const response = await post(e, session, token, events(1));
      expect(response.status).toBe(401);
      expect(response.headers.get(REASON_HEADER)).toBe("token");
    }
    // A session no code started cannot be written.
    expect((await post(e, "ZZZZ9999", one.token, events(1))).status).toBe(401);
    const read = await (await handle(get(`/v1/${one.session}/events`), e)).json();
    expect(read.events.length).toBe(2);
  });

  it("reads back the events in order, after a seq", async () => {
    const e = env();
    const { session, token } = await started(e);
    await post(e, session, token, events(3));
    await post(e, session, token, events(2, "player.state"));
    const all = await (await handle(get(`/v1/${session}/events`), e)).json();
    expect(all.events.map((x: { seq: number }) => x.seq)).toEqual([1, 2, 3, 4, 5]);
    const later = await (await handle(get(`/v1/${session}/events?after=2`), e)).json();
    expect(later.events.map((x: { seq: number }) => x.seq)).toEqual([3, 4, 5]);
    expect(later.events[1].type).toBe("player.state");
    expect((await (await handle(get(`/v1/${session}/events?after=0&limit=2`), e)).json()).more).toBe(true);
  });

  it("lists the recent sessions for 24 hours", async () => {
    const e = env();
    const one = await started(e, 1_000);
    const two = await started(e, 2_000);
    const list = await (await handle(get("/v1/sessions"), e, 3_000)).json();
    expect(list.sessions.map((s: { session: string }) => s.session).sort()).toEqual([one.session, two.session].sort());
    const later = await (await handle(get("/v1/sessions"), e, 1_500 + RETENTION_MS)).json();
    expect(later.sessions.map((s: { session: string }) => s.session)).toEqual([two.session]);
    expect(e.DIAG.storages.has(INDEX_NAME)).toBe(true);
  });

  it("accepts session ids of 6 to 12 letters and digits only, and answers 404 and 405 elsewhere", async () => {
    const e = env();
    for (const bad of ["abc12", "abcdefghijklm", "abc-123", "~index", "~codes"]) expect((await post(e, bad, "t", events(1))).status, bad).toBe(400);
    expect((await handle(get("/other"), e)).status).toBe(404);
    expect((await handle(new Request(`${BASE}/v1/ABCD2345/events`, { method: "DELETE" }), e)).status).toBe(405);
    expect((await handle(get("/v1/claim"), e)).status).toBe(405);
  });

  it("serves the viewer, which reaches only this relay", async () => {
    const response = await handle(get("/", null), env());
    expect(response.headers.get("content-security-policy")).toContain("connect-src 'self'");
    expect(await response.text()).toContain("Read key");
  });
});

/** The player's "Report a playback problem": a session without a code. */
describe("reports", () => {
  const report = (e: Env, now = 1_000) => handle(new Request(`${BASE}/v1/report`, { method: "POST", body: "{}" }), e, now);

  it("opens a session without a code, as any other and marked in the list", async () => {
    const e = env();
    const coded = await started(e, 1_000);
    const response = await report(e, 2_000);
    expect(response.status).toBe(200);
    const { session, token } = await response.json();
    expect(session).toMatch(/^[A-Z2-9]{8}$/);
    expect(token).toMatch(/^[0-9a-f]{64}$/);
    // Late enough for the index to hear of the batch: the mark stays.
    expect((await post(e, session, token, events(2, "viewer.report"), 60_000)).status).toBe(200);
    expect((await post(e, session, coded.token, events(1))).status).toBe(401);
    expect((await (await handle(get(`/v1/${session}/events`), e)).json()).events.length).toBe(2);
    const { sessions } = await (await handle(get("/v1/sessions"), e, 61_000)).json();
    const listed = new Map(sessions.map((s: { session: string }) => [s.session, s]));
    expect(listed.get(session)).toMatchObject({ report: true, events: 2 });
    expect(listed.get(coded.session)).not.toHaveProperty("report");
    expect(e.DIAG.storages.get(session)!.alarm).toBe(2_000 + RETENTION_MS);
  });

  it("opens so many an hour, apart from the codes, then 429 until the hour is over", async () => {
    const e = env();
    for (let i = 0; i < MAX_REPORTS_PER_HOUR; i++) expect((await report(e, 1_000 + i)).status).toBe(200);
    const held = await report(e, 2_000);
    expect(held.status).toBe(429);
    expect(held.headers.get(REASON_HEADER)).toBe("too-many");
    await started(e, 3_000);
    expect((await report(e, 1_000 + 60 * 60 * 1000)).status).toBe(200);
  });

  it("takes a POST only, and nothing until the read key is set", async () => {
    expect((await handle(get("/v1/report"), env())).status).toBe(405);
    expect((await report({ DIAG: namespace() })).status).toBe(503);
  });
});

describe("limits", () => {
  it("refuses bodies that are not a batch of events", async () => {
    const e = env();
    const { session, token } = await started(e);
    for (const body of ["not json", { events: [] }, { events: [{ t: 1 }] }, { events: ["text"] }]) {
      expect((await post(e, session, token, body)).status).toBe(400);
    }
  });

  it("answers 413 too-large past the size of a request, and the session goes on", async () => {
    const e = env();
    const { session, token } = await started(e);
    expect((await post(e, session, token, events(MAX_BATCH_EVENTS))).status).toBe(200);
    const big = { events: [{ type: "x", pad: "a".repeat(MAX_BODY_BYTES) }] };
    for (const body of [events(MAX_BATCH_EVENTS + 1), big, { events: [{ type: "x", pad: "a".repeat(5000) }] }]) {
      const response = await post(e, session, token, body);
      expect(response.status).toBe(413);
      expect(response.headers.get(REASON_HEADER)).toBe("too-large");
    }
    expect((await post(e, session, token, events(1))).status).toBe(200);
  });

  it("answers 429 session-full once a session is full", async () => {
    const e = env();
    const { session, token } = await started(e);
    const batch = { events: Array.from({ length: 20 }, () => ({ type: "x", pad: "a".repeat(3000) })) };
    let status = 200;
    let sent = 0;
    while (status === 200 && sent < 1000) {
      status = (await post(e, session, token, batch)).status;
      sent++;
    }
    expect(status).toBe(429);
    expect(sent * JSON.stringify(batch).length).toBeGreaterThan(MAX_SESSION_BYTES);
    expect((await post(e, session, token, batch)).headers.get(REASON_HEADER)).toBe("session-full");
  });

  it("expires a session 24 hours after it started", async () => {
    const storage = new MemoryStorage();
    const store = new SessionStore(storage);
    expect(await store.open("aa", 5_000)).toBe(true);
    expect(await store.open("bb", 6_000)).toBe(false);
    expect(storage.alarm).toBe(5_000 + RETENTION_MS);
    await store.append([{ type: "x" }], 10, 9_000, "aa");
    await store.expire();
    expect((await store.read(0, 10)).events).toEqual([]);
  });
});
