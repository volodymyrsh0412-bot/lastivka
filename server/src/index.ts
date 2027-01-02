// Сервер «Ластівки» для Cloudflare Workers.
// Сервер не бачить тексту повідомлень: телефони шифрують усе самі.
// Але сервер бачить, хто кому і коли пише. Про це сказано в правилах приватності.

import { emailEnabled, emailHmac, cleanEmail, sendCode } from "./email";
import type { Env } from "./env";
import { Directory } from "./directory";
import { Mailbox, type Incoming, type RateLimit } from "./mailbox";
import { Group, MAX_ROOM_PEOPLE, MAX_HALL_ROOMS, ROOM_CAPS, type Role } from "./group";
import { Blob, MAX_BLOB } from "./blob";
import { DAY, HttpError, checkHandle, checkPow, cleanName, json, now, randomId, sha256b64, verifyEd25519 } from "./util";
import { landingPage, homePage, privacyPage, downloadUrl, googleOffPage } from "./pages";

export { Directory, Mailbox, Group, Blob };

const SERVER_VERSION = 2;

function ns<T extends Rpc.DurableObjectBranded | undefined>(env: Env, n: DurableObjectNamespace<T & Rpc.DurableObjectBranded>) {
  return env.JURISDICTION ? n.jurisdiction(env.JURISDICTION as DurableObjectJurisdiction) : n;
}
const dir = (env: Env) => ns(env, env.DIRECTORY).get(ns(env, env.DIRECTORY).idFromName("global"));
const mb = (env: Env, id: string) => ns(env, env.MAILBOX).get(ns(env, env.MAILBOX).idFromName(id));
const grp = (env: Env, id: string) => ns(env, env.GROUP).get(ns(env, env.GROUP).idFromName(id));
const blob = (env: Env, id: string) => ns(env, env.BLOB).get(ns(env, env.BLOB).idFromName(id));

interface Auth { user: string; role: string; deviceId: string; trusted: boolean; restrictedUntil: number }

const HOUR = 3600 * 1000;

/** Обмеження частоти для того, хто ввійшов. Перевіряється в його ж скриньці разом із токеном. */
function userLimit(path: string, m: string): RateLimit | undefined {
  if (m !== "POST") return path === "/v1/search" ? { key: "search", n: 60, windowMs: HOUR } : undefined;
  if (path === "/v1/send" || /^\/v1\/groups\/[a-z0-9]+\/send$/.test(path)) return { key: "send", n: 2000, windowMs: HOUR };
  // 12: сигнали з'єднання й повідомлення між людьми з кімнати — той самий ліміт, що й звичайні повідомлення.
  if (/^\/v1\/rooms\/[a-z0-9]+\/(olm|here)$/.test(path)) return { key: "send", n: 2000, windowMs: HOUR };
  // 14: коридори. Вхід у кімнату (там перевіряється пароль) — окремий ліміт; сама пауза після 5 спроб — у коридорі.
  if (/^\/v1\/halls\/[a-z0-9]+\/(ping|exit|rooms\/[a-z0-9]+\/olm)$/.test(path)) return { key: "send", n: 2000, windowMs: HOUR };
  if (/^\/v1\/halls\/[a-z0-9]+\/rooms\/[a-z0-9]+\/enter$/.test(path)) return { key: "room_enter", n: 600, windowMs: HOUR };
  const table: Record<string, [number, number]> = {
    "/v1/keys/claim": [300, HOUR], "/v1/invites/accept": [30, HOUR], "/v1/friends/request": [50, DAY],
    "/v1/report": [20, DAY], "/v1/groups": [30, DAY], "/v1/rooms": [10, DAY], "/v1/rooms/join": [30, HOUR], "/v1/halls": [10, DAY], "/v1/halls/join": [30, HOUR], "/v1/blobs": [300, DAY], "/v1/turn": [300, DAY], "/v1/turn/usage": [300, DAY],
  };
  const t = table[path];
  return t ? { key: path, n: t[0], windowMs: t[1] } : undefined;
}

async function authenticate(req: Request, env: Env, limit?: RateLimit): Promise<Auth | null> {
  const h = req.headers.get("authorization") ?? "";
  const url = new URL(req.url);
  const token = h.startsWith("Bearer ") ? h.slice(7) : url.searchParams.get("token") ?? "";
  const dot = token.indexOf(".");
  if (dot < 1) return null;
  const user = token.slice(0, dot);
  if (!/^[a-z0-9]{8,40}$/.test(user)) return null;
  const r = await mb(env, user).auth(await sha256b64(token.slice(dot + 1)), limit);
  return r ? { user, ...r } : null;
}

function wsRequest(req: Request, auth: Auth, role: string) {
  const h = new Headers(req.headers);
  h.set("x-lastivka-role", role);
  h.set("x-lastivka-device", auth.deviceId);
  h.set("x-lastivka-trusted", auth.trusted && !auth.restrictedUntil ? "1" : "0");
  return new Request(req, { headers: h });
}

async function body(req: Request): Promise<any> {
  const len = Number(req.headers.get("content-length") ?? 0);
  if (len > 2 * 1024 * 1024) throw new HttpError(413, "too_big");
  try {
    return await req.json();
  } catch {
    throw new HttpError(400, "bad_json");
  }
}

function ip(req: Request, env?: Env) {
  // Лише для автоматичних перевірок на комп'ютері: підмінити адресу.
  if (env?.TEST_HOOKS === "1" && req.headers.get("x-test-ip")) return req.headers.get("x-test-ip")!;
  return req.headers.get("cf-connecting-ip") ?? "local";
}

/** Адреса зберігається не сама, а відбитком разом з акаунтом. */
async function ipKey(req: Request, env: Env, user: string) {
  return (await sha256b64(`${ip(req, env)}|${user}`)).slice(0, 22);
}

function requireConfirmed(auth: Auth) {
  if (auth.restrictedUntil > 0) throw new HttpError(403, "not_confirmed", String(auth.restrictedUntil));
}

async function limit(env: Env, key: string, n: number, windowMs: number) {
  if (!(await dir(env).hit(key, n, windowMs))) throw new HttpError(429, "slow_down");
}

async function newToken(user: string) {
  const secret = randomId(32);
  return { token: `${user}.${secret}`, hash: await sha256b64(secret) };
}

/** Службова подія від сервера (не зашифрована, бо в ній немає тексту листування). */
// ---------- зб. 11, пункт 3: посередник для дзвінків ----------
const GB = 1e9;
/** quota — безкоштовно на місяць; warn — попередити власника; stop — більше не видавати цю службу цього місяця. */
const TURN_LIMITS: Record<string, { quota: number; warn: number; stop: number }> = {
  cloudflare: { quota: 1000, warn: 800, stop: 950 },
  metered: { quota: 20, warn: 16, stop: 19 },
};
function monthKey(): string { const d = new Date(now()); return `${d.getUTCFullYear()}-${String(d.getUTCMonth() + 1).padStart(2, "0")}`; }

async function fetchTurn(env: Env, provider: string): Promise<unknown[] | null> {
  // Перевірки на комп'ютері: вигадані служби замість справжніх (ключів там немає).
  if (env.TEST_HOOKS === "1") {
    const fake = JSON.parse((await dir(env).kvGet("turn_fake")) ?? "{}") as Record<string, string>;
    if (fake[provider] === "ok") return [{ urls: [`turn:${provider}.test:3478`], username: "u", credential: "p" }];
    if (fake[provider] === "down") return null;
  }
  try {
    if (provider === "cloudflare") {
      if (!env.CF_TURN_KEY_ID || !env.CF_TURN_API_TOKEN) return null;
      const r = await fetch(`https://rtc.live.cloudflare.com/v1/turn/keys/${env.CF_TURN_KEY_ID}/credentials/generate-ice-servers`, {
        method: "POST", headers: { Authorization: `Bearer ${env.CF_TURN_API_TOKEN}`, "Content-Type": "application/json" }, body: JSON.stringify({ ttl: 86400 }),
      });
      if (!r.ok) return null;
      const j = (await r.json()) as { iceServers?: unknown };
      const list = Array.isArray(j.iceServers) ? j.iceServers : j.iceServers ? [j.iceServers] : [];
      return list.length ? list : null;
    }
    if (provider === "metered") {
      const app = env.METERED_APP ?? ""; const key = env.METERED_API_KEY ?? "";
      if (!/^[a-z0-9-]{1,63}$/.test(app) || !key) return null;
      const r = await fetch(`https://${app}.metered.live/api/v1/turn/credentials?apiKey=${encodeURIComponent(key)}`);
      if (!r.ok) return null;
      const list = (await r.json()) as unknown;
      return Array.isArray(list) && list.length ? list : null;
    }
  } catch { /* служба не відповіла */ }
  return null;
}

async function turnConfigured(env: Env, provider: string): Promise<boolean> {
  if (env.TEST_HOOKS === "1") { const fake = JSON.parse((await dir(env).kvGet("turn_fake")) ?? "{}") as Record<string, string>; if (fake[provider]) return true; }
  if (provider === "cloudflare") return !!(env.CF_TURN_KEY_ID && env.CF_TURN_API_TOKEN);
  return !!(env.METERED_APP && env.METERED_API_KEY);
}

/** Дзвінок спершу пробує напряму (STUN); посередник — лише коли напряму не вийшло (так працює ICE). */
async function turnServers(env: Env): Promise<Record<string, unknown>> {
  const stun = { urls: ["stun:stun.cloudflare.com:3478", "stun:stun.cloudflare.com:443"] };
  const usage = await dir(env).turnUsage(monthKey());
  let anyConfigured = false; let exhausted = false;
  for (const provider of ["cloudflare", "metered"]) {
    if (!(await turnConfigured(env, provider))) continue;
    anyConfigured = true;
    if ((usage[provider] ?? 0) >= TURN_LIMITS[provider].stop * GB) { exhausted = true; continue; }
    const list = await fetchTurn(env, provider);
    if (list) return { ice_servers: [stun, ...list], turn: true, provider };
  }
  return { ice_servers: [stun], turn: false, turn_reason: exhausted ? "limit" : anyConfigured ? "error" : "none" };
}

/** Попередження власникові (OWNER_HANDLE) у його Ластівку. */
async function ownerNotice(env: Env, e: Record<string, unknown>) {
  const handle = (env.OWNER_HANDLE ?? "").replace(/^@/, "").trim().toLowerCase();
  if (!handle) { console.log("owner notice (OWNER_HANDLE не задано):", JSON.stringify(e)); return; }
  const id = await dir(env).byHandle(handle);
  if (id) await sys(env, id, { kind: "owner_notice", ...e, ts: now() });
}

async function sys(env: Env, to: string, event: Record<string, unknown>) {
  await mb(env, to).deliver({ id: randomId(12), sender: "server", type: 100, body: JSON.stringify(event) }, true);
}

async function publicName(env: Env, user: string): Promise<string> {
  const p = await mb(env, user).profile(null);
  return (p?.name as string) ?? "";
}

async function makeFriends(env: Env, a: string, b: string, via: string) {
  const [na, nb] = await Promise.all([publicName(env, a), publicName(env, b)]);
  await mb(env, a).setContact(b, "friend", nb);
  await mb(env, b).setContact(a, "friend", na);
  await sys(env, a, { kind: "friend", user: b, name: nb, via });
  await sys(env, b, { kind: "friend", user: a, name: na, via });
}

async function groupEvent(env: Env, groupId: string, event: Record<string, unknown>, extra: string[] = []) {
  const g = grp(env, groupId);
  const info = await g.info();
  const ids = new Set<string>([...(await g.memberIds()), ...extra]);
  await Promise.all([...ids].map((u) => sys(env, u, { kind: "group", group: groupId, info, ...event })));
}

// ---------- 12: кімнати ----------
/** Скільки своїх кімнат може мати одна людина. Змінити — тут. Скільки людей у кімнаті — MAX_ROOM_PEOPLE у group.ts. */
const MAX_OWN_ROOMS = 1;

/** Опис кімнати для людини: адміністратор бачить обидва імені, звичайний учасник — лише псевдоніми. */
async function roomInfoFor(env: Env, rid: string, viewer: string) {
  const g = grp(env, rid);
  const s = await g.roomSummary(viewer);
  let names: Record<string, { name: string; handle: string | null }> | undefined;
  if (s?.owner === viewer) {
    names = {};
    for (const u of await g.roomPeopleIds()) names[u] = await mb(env, u).roomIdentity();
  }
  return g.roomInfo(viewer, names);
}

/** 14: повний опис коридору для людини: кімнати, хто де, доступ; адміністратор бачить обидва імені. */
async function hallInfoFor(env: Env, hid: string, viewer: string) {
  const g = grp(env, hid);
  let names: Record<string, { name: string; handle: string | null }> | undefined;
  const s = await g.roomSummary(viewer);
  if (!s) return null;
  if (s.owner === viewer) {
    names = {};
    for (const u of await g.roomPeopleIds()) names[u] = await mb(env, u).roomIdentity();
  }
  return g.hallInfo(viewer, names);
}

/** 15: дію повторити один раз: після оновлення сервера чи короткого збою перша спроба може не вдатися. */
async function steady<T>(f: () => Promise<T>): Promise<T> {
  try { return await f(); } catch { return await f(); }
}

/** Кімнати людини. Своя має бути в списку завжди, навіть якщо колись із нього випала. */
async function myRooms(box: DurableObjectStub<Mailbox>): Promise<string[]> {
  const list = await box.rooms();
  for (const own of await box.ownRooms()) if (!list.includes(own)) { await box.roomAdd(own); list.push(own); }
  return list;
}

function hallLimits() { return { own: MAX_OWN_ROOMS, rooms: MAX_HALL_ROOMS, people: MAX_ROOM_PEOPLE, caps: ROOM_CAPS }; }

/**
 * Дії коридору, спільні для старих шляхів /v1/rooms/{id} (програми 12 і 13) і нових /v1/halls/{id}.
 * fresh — новий шлях: у відповідь іде повний опис коридору (hallInfo), а не опис «однієї кімнати».
 */
// eslint-disable-next-line @typescript-eslint/no-explicit-any
async function roomsLegacy(req: Request, env: Env, me: string, box: DurableObjectStub<Mailbox>, rid: string, action: string, b: any, fresh = true): Promise<Response> {
  const m = req.method;
  const g = grp(env, rid);
  const infoFor = (id: string, who: string) => (fresh ? hallInfoFor(env, id, who) : roomInfoFor(env, id, who));
  const changed = async (extra: Record<string, unknown> = {}) => { await g.roomBroadcast({ kind: "room_changed", room: rid, ...extra }); };
    if (action === "/here" && m === "POST") {
      const inside = b.inside !== false;
      const r = await g.roomHere(me, inside);
      if (r.changed) await g.presence(inside ? "enter" : "leave", me, r.room);
      return json({ here: r.here });
    }
    if (action === "/testage" && m === "POST" && env.TEST_HOOKS === "1") { await g.roomTestAge(String(b.user ?? me), Number(b.ms ?? 0)); return json({ ok: true }); }
    if (action === "/olm" && m === "POST") {
      // Сигнал з'єднання або повідомлення людині з кімнати. Сервер сам перевіряє, що обоє зараз прийняті в цю кімнату.
      const to = String(b.to ?? "");
      if (to === me || !(await g.isMember(to))) throw new HttpError(403, "not_member");
      if (typeof b.id !== "string" || b.id.length > 64 || typeof b.body !== "string" || b.body.length > 64 * 1024) throw new HttpError(400, "bad_message");
      const type = Number(b.type);
      if (![0, 1].includes(type)) throw new HttpError(400, "bad_type");
      return json(await mb(env, to).deliver({ id: b.id, sender: me, type, body: b.body, group: rid }));
    }
    if (action === "/nick" && m === "POST") {
      const nick = cleanName(b.nick, 40);
      if (!nick) throw new HttpError(400, "bad_name");
      await g.roomSetNick(me, nick);
      await changed();
      return json({ info: await infoFor(rid, me) });
    }
    if (action === "/leave" && m === "POST") {
      await g.roomLeave(me);
      await box.roomDrop(rid);
      await changed({ event: "left", user: me });
      return json({ ok: true });
    }
    if (action === "/invite" && m === "POST") {
      if (typeof b.hash !== "string" || !/^[A-Za-z0-9_-]{20,64}$/.test(b.hash)) throw new HttpError(400, "bad_hash");
      const s = await g.roomSummary(me);
      if (s?.owner !== me) throw new HttpError(403, "not_admin");
      const old = await g.invite();
      await g.roomSetInvite(me, b.hash);
      if (old) await dir(env).removeInvite(old, me);
      await dir(env).addInvite(b.hash, me, "room", rid, 3650, 100000);
      return json({ ok: true });
    }
    if (action === "/uninvite" && m === "POST") {
      const old = await g.invite();
      await g.roomSetInvite(me, null);
      if (old) await dir(env).removeInvite(old, me);
      return json({ ok: true });
    }
    if (action === "/answer" && m === "POST") {
      const user = String(b.user ?? "");
      const r = await g.roomAnswer(me, user, !!b.ok);
      if (r === "full") throw new HttpError(409, "room_full");
      if (r === "added") {
        await mb(env, user).roomAdd(rid);
        const s = await g.roomSummary(me);
        await sys(env, user, { kind: "room_added", room: rid, name: s?.name ?? "", hall: (await g.info())?.name ?? "" });
        await changed({ event: "added", user });
      }
      return json({ result: r, info: await infoFor(rid, me) });
    }
    if (action === "/remove" && m === "POST") {
      const user = String(b.user ?? "");
      await g.roomRemove(me, user);
      await mb(env, user).roomDrop(rid);
      await sys(env, user, { kind: "room_removed", room: rid });
      await changed({ event: "removed", user });
      return json({ info: await infoFor(rid, me) });
    }
    if (action === "/unban" && m === "POST") {
      const user = String(b.user ?? "");
      const r = await g.roomUnban(me, user);
      if (r === "full") throw new HttpError(409, "room_full");
      if (r === "added") {
        await mb(env, user).roomAdd(rid);
        const s = await g.roomSummary(me);
        await sys(env, user, { kind: "room_added", room: rid, name: s?.name ?? "", hall: (await g.info())?.name ?? "" });
        await changed({ event: "added", user });
      }
      return json({ result: r, info: await infoFor(rid, me) });
    }
    if (action === "/name" && m === "POST") {
      const name = cleanName(b.name, 60);
      if (!name) throw new HttpError(400, "bad_name");
      await g.roomSetName(me, name);
      await changed();
      return json({ info: await infoFor(rid, me) });
    }
    if (action === "/playing" && m === "POST") {
      let p: Record<string, unknown> | null = null;
      if (b.type === "radio") {
        const url = String(b.url ?? "");
        if (!/^https?:\/\/[^\s]{3,1000}$/.test(url)) throw new HttpError(400, "bad_url");
        p = { type: "radio", url, title: cleanName(b.title, 100) };
      } else if (b.type === "music") p = { type: "music", title: cleanName(b.title, 200) };
      await g.roomSetPlaying(me, p);
      await changed({ event: "playing" });
      return json({ info: await infoFor(rid, me) });
    }
    if (action === "/board" && m === "POST") {
      const op = String(b.op ?? "");
      const id = op === "add" ? randomId(8) : String(b.id ?? "");
      const text = String(b.text ?? "").trim().slice(0, 500);
      if (op !== "delete" && !text) throw new HttpError(400, "bad_text");
      await g.roomBoard(me, op, id, text);
      await changed({ event: op === "add" ? "board" : "board_edit" });
      return json({ info: await infoFor(rid, me) });
    }
    if (action === "/callall" && m === "POST") {
      const who = await g.roomCallAll(me);
      const s = await g.roomSummary(me);
      await g.roomBroadcast({ kind: "room_call", room: rid, name: s?.name ?? "", nick: s?.nick ?? "" }, who);
      return json({ called: who.length });
    }
    if (action === "/delete" && m === "POST") {
      const s = await g.roomSummary(me);
      if (s?.owner !== me) throw new HttpError(403, "not_admin");
      const ids = await g.memberIds();
      const old = await g.invite();
      if (old) await dir(env).removeInvite(old, me);
      await g.roomBroadcast({ kind: "room_deleted", room: rid, name: s.name }, ids.filter((u) => u !== me));
      await Promise.all(ids.map((u) => mb(env, u).roomDrop(rid)));
      await g.wipe();
      return json({ ok: true });
    }
    throw new HttpError(404, "not_found");
}

async function handleApi(req: Request, env: Env, url: URL): Promise<Response> {
  const path = url.pathname;
  const m = req.method;

  // ---------- без входу ----------
  if (path === "/v1/config" && m === "GET") {
    return json({
      version: SERVER_VERSION,
      google: !!(env.GOOGLE_CLIENT_ID && env.GOOGLE_CLIENT_SECRET),
      push: !!env.FCM_SERVICE_ACCOUNT,
      calls: true,
      turn: !!(env.CF_TURN_KEY_ID && env.CF_TURN_API_TOKEN),
      email: emailEnabled(env),
      pow_bits: Number(env.POW_BITS ?? 18),
      max_blob: MAX_BLOB,
      download: downloadUrl(env),
    });
  }

  // Лише для перевірок на комп'ютері: квиток Google без самого Google.
  if (path === "/v1/test/turn" && m === "POST" && env.TEST_HOOKS === "1") {
    const b = await body(req);
    if (b.fake !== undefined) await dir(env).kvSet("turn_fake", JSON.stringify(b.fake ?? {}));
    if (b.reset === true) await dir(env).turnReset(monthKey());
    return json({ ok: true, usage: await dir(env).turnUsage(monthKey()) });
  }
  if (path === "/v1/test/ticket" && m === "POST" && env.TEST_HOOKS === "1") {
    const b = await body(req);
    return json({ ticket: await dir(env).putTicket({ sub: String(b.sub ?? "test-sub") } as never) });
  }

  if (path === "/v1/register/challenge" && m === "GET") {
    await limit(env, `chal:${ip(req, env)}`, Math.max(30, Number(env.REGISTER_PER_IP ?? 5) * 6), 3600 * 1000);
    return json({ challenge: await dir(env).challenge(), bits: Number(env.POW_BITS ?? 18) });
  }

  if (path === "/v1/register" && m === "POST") {
    const b = await body(req);
    const name = cleanName(b.name);
    if (typeof b.ed25519 !== "string" || typeof b.curve25519 !== "string") throw new HttpError(400, "bad_keys");
    if (!(await dir(env).useChallenge(String(b.challenge ?? "")))) throw new HttpError(400, "bad_challenge");
    if (!(await checkPow(String(b.challenge), String(b.nonce ?? ""), Number(env.POW_BITS ?? 18)))) throw new HttpError(400, "bad_pow");
    if (!(await verifyEd25519(b.ed25519, `lastivka-register:${b.challenge}:${b.curve25519}`, String(b.sig ?? "")))) throw new HttpError(400, "bad_sig");
    await limit(env, `reg:${ip(req, env)}`, Number(env.REGISTER_PER_IP ?? 5), DAY);
    const { id, handle } = await dir(env).addUser(name);
    const t = await newToken(id);
    const deviceId = randomId(10);
    await mb(env, id).setup({ id, name, handle, ed25519: b.ed25519, curve25519: b.curve25519, tokenHash: t.hash, deviceId, deviceName: cleanName(b.device ?? "Телефон") });
    return json({ user_id: id, handle, token: t.token, device_id: deviceId });
  }

  const invMatch = path.match(/^\/v1\/invites\/([A-Za-z0-9_-]{20,64})$/);
  if (invMatch && m === "GET") {
    await limit(env, `invq:${ip(req, env)}`, 60, 3600 * 1000);
    const i = await dir(env).invite(invMatch[1]);
    if (!i) return json({ valid: false });
    if (i.kind === "group") {
      const info = await grp(env, i.target!).info();
      return json({ valid: i.valid, kind: "group", name: info?.name ?? "", inviter_name: await publicName(env, i.inviter) });
    }
    if (i.kind === "room") {
      // 12: запрошення в кімнату. Кличе адміністратор — його псевдонім у кімнаті не таємниця для запрошених, але показуємо ім'я з Ластівки, як у друзів.
      const info = await grp(env, i.target!).info();
      return json({ valid: i.valid && !!info, kind: "room", room: i.target, name: info?.name ?? "", inviter_name: await publicName(env, i.inviter) });
    }
    return json({ valid: i.valid, kind: i.kind, inviter_name: await publicName(env, i.inviter) });
  }

  if (path === "/v1/login/info" && m === "POST") {
    const b = await body(req);
    await limit(env, `logininfo:${ip(req, env)}`, 30, 3600 * 1000);
    const user = b.handle ? await dir(env).byHandle(checkHandle(b.handle)) : null;
    if (!user) throw new HttpError(404, "no_user");
    const info = await mb(env, user).loginInfo(await ipKey(req, env, user));
    if (!info) throw new HttpError(404, "no_user");
    return json({ user_id: user, ...info });
  }

  if (path === "/v1/login" && m === "POST") {
    const b = await body(req);
    await limit(env, `login:${ip(req, env)}`, 20, 3600 * 1000);
    let user: string | null = null;
    let viaGoogle = false;
    if (b.google_ticket) {
      const t = await dir(env).takeTicket(String(b.google_ticket));
      if (!t) throw new HttpError(403, "bad_ticket");
      // Зб. 10: кілька акаунтів з одним Google — програма питає, до якого, і передає user.
      const all = await dir(env).byGoogleAll(t.sub);
      user = typeof b.user === "string" && b.user ? (all.includes(b.user) ? b.user : null) : (all[0] ?? null);
      viaGoogle = true;
    } else if (b.handle) {
      user = await dir(env).byHandle(checkHandle(b.handle));
    }
    if (!user) throw new HttpError(404, "no_user");
    const t = await newToken(user);
    const deviceId = randomId(10);
    const r = await mb(env, user).login(typeof b.verifier === "string" ? b.verifier : null, viaGoogle, t.hash, deviceId, cleanName(b.device ?? "Новий телефон"), await ipKey(req, env, user));
    return json({ user_id: user, token: t.token, device_id: deviceId, profile: r.profile, restricted_until: r.restricted_until, tfa: (r as { tfa?: boolean }).tfa === true });
  }

  // Зб. 10, пункт 8: «Забув пароль» — новий телефон без пароля; далі Google чи пошта і «Так, це я» або 24 години.
  if (path === "/v1/login/reset" && m === "POST") {
    const b = await body(req);
    await limit(env, `reset:${ip(req, env)}`, 10, 3600 * 1000);
    const user = b.handle ? await dir(env).byHandle(checkHandle(b.handle)) : null;
    if (!user) throw new HttpError(404, "no_user");
    const t = await newToken(user);
    const deviceId = randomId(10);
    await mb(env, user).resetStart(t.hash, deviceId, cleanName(b.device ?? "Новий телефон"), await ipKey(req, env, user));
    return json({ user_id: user, token: t.token, device_id: deviceId });
  }

  // ---------- вхід через Google (проєкт Google створює власник) ----------
  if (path === "/v1/google/start" && m === "GET") {
    if (!env.GOOGLE_CLIENT_ID) return new Response(googleOffPage(), { status: 503, headers: { "content-type": "text/html; charset=utf-8" } });
    const state = (url.searchParams.get("state") ?? "").replace(/[^A-Za-z0-9_-]/g, "").slice(0, 64);
    const q = new URLSearchParams({
      client_id: env.GOOGLE_CLIENT_ID, redirect_uri: `${url.origin}/v1/google/callback`, response_type: "code",
      scope: "openid email https://www.googleapis.com/auth/drive.file https://www.googleapis.com/auth/drive.appdata",
      access_type: "offline", prompt: "consent", state,
    });
    return Response.redirect(`https://accounts.google.com/o/oauth2/v2/auth?${q}`, 302);
  }

  if (path === "/v1/google/callback" && m === "GET") {
    if (!env.GOOGLE_CLIENT_ID || !env.GOOGLE_CLIENT_SECRET) return new Response(googleOffPage(), { status: 503, headers: { "content-type": "text/html; charset=utf-8" } });
    const code = url.searchParams.get("code");
    const state = (url.searchParams.get("state") ?? "").replace(/[^A-Za-z0-9_-]/g, "");
    if (!code) return new Response("Вхід скасовано", { status: 400, headers: { "content-type": "text/plain; charset=utf-8" } });
    const res = await fetch("https://oauth2.googleapis.com/token", {
      method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ code, client_id: env.GOOGLE_CLIENT_ID, client_secret: env.GOOGLE_CLIENT_SECRET, redirect_uri: `${url.origin}/v1/google/callback`, grant_type: "authorization_code" }),
    });
    if (!res.ok) throw new HttpError(502, "google_failed");
    const tok = (await res.json()) as { id_token: string; access_token: string; refresh_token?: string; expires_in: number };
    const payload = JSON.parse(atob(tok.id_token.split(".")[1].replace(/-/g, "+").replace(/_/g, "/")));
    const ticket = await dir(env).putTicket({ sub: payload.sub, email: payload.email, access_token: tok.access_token, refresh_token: tok.refresh_token ?? null, expires_in: tok.expires_in });
    const target = `lastivka://google?ticket=${ticket}&state=${state}`;
    return new Response(`<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>Ластівка</title><p><a href="${target}">Повернутися в Ластівку</a></p><script>location.href=${JSON.stringify(target)}</script>`, { headers: { "content-type": "text/html; charset=utf-8" } });
  }

  if (path === "/v1/google/redeem" && m === "POST") {
    const b = await body(req);
    const t = await dir(env).takeTicket(String(b.ticket ?? ""));
    if (!t) throw new HttpError(403, "bad_ticket");
    const all = await dir(env).byGoogleAll(t.sub);
    const user = all[0] ?? null;
    // Новий квиток для входу, бо цей уже використано.
    const login = await dir(env).putTicket({ sub: t.sub });
    const users = await Promise.all(all.map(async (u) => ({ id: u, name: await publicName(env, u) })));
    return json({ email: t.email, access_token: t.access_token, refresh_token: t.refresh_token, expires_in: t.expires_in, existing_user: user, existing_users: users, login_ticket: login, link_ticket: await dir(env).putTicket({ sub: t.sub }) });
  }

  if (path === "/v1/google/refresh" && m === "POST") {
    if (!env.GOOGLE_CLIENT_ID || !env.GOOGLE_CLIENT_SECRET) throw new HttpError(501, "google_off");
    const b = await body(req);
    await limit(env, `grefresh:${ip(req, env)}`, 120, 3600 * 1000);
    const res = await fetch("https://oauth2.googleapis.com/token", {
      method: "POST", headers: { "content-type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ client_id: env.GOOGLE_CLIENT_ID, client_secret: env.GOOGLE_CLIENT_SECRET, refresh_token: String(b.refresh_token ?? ""), grant_type: "refresh_token" }),
    });
    if (!res.ok) throw new HttpError(403, "google_refresh_failed");
    const tok = (await res.json()) as { access_token: string; expires_in: number };
    return json({ access_token: tok.access_token, expires_in: tok.expires_in });
  }

  // ---------- далі лише після входу ----------
  const auth = await authenticate(req, env, userLimit(path, m));
  if (!auth) throw new HttpError(401, "unauthorized");
  const me = auth.user;
  const box = mb(env, me);

  // Пристрій, на якому вже відкрито акаунт на іншому телефоні, може лише відповісти «Це ви?».
  if (auth.role === "wait") {
    // Зб. 10, пункт 8: вхід чекає підтвердження. До того — ні повідомлень, ні друзів, ні дзвінків.
    if (path === "/v1/login/status" && m === "GET") return json({ ...(await box.waitInfo(auth.deviceId)), email_on: emailEnabled(env) });
    if (path === "/v1/login/email/start" && m === "POST") {
      const b = await body(req);
      await limit(env, `mail:${ip(req, env)}`, 20, 3600 * 1000);
      const email = cleanEmail(b.email);
      if (!emailEnabled(env) || !email) throw new HttpError(400, "bad_email");
      const h = await emailHmac(env, email);
      // Чи є така пошта — не кажемо: відповідь завжди однакова.
      if (await box.emailMatches(h)) { const code = await box.codeStart("login", h, auth.deviceId); if (code) await sendCode(env, email, code); }
      return json({ ok: true });
    }
    if (path === "/v1/login/email/verify" && m === "POST") {
      const b = await body(req);
      if (!(await box.codeCheck("login", String(b.code ?? ""), auth.deviceId))) throw new HttpError(403, "bad_code");
      return json(await box.factorDone(auth.deviceId, "email"));
    }
    if (path === "/v1/login/google" && m === "POST") {
      const b = await body(req);
      const t = await dir(env).takeTicket(String(b.ticket ?? ""));
      if (!t || (await box.googleSub()) !== t.sub) throw new HttpError(403, "bad_ticket");
      return json(await box.factorDone(auth.deviceId, "google"));
    }
    if (path === "/v1/test/code" && m === "GET" && env.TEST_HOOKS === "1") return json({ code: await box.testCode() });
    throw new HttpError(403, "login_waiting", String(auth.restrictedUntil));
  }

  if (auth.role !== "active") {
    if (path === "/v1/devices/answer" && m === "POST") {
      const b = await body(req);
      return json(await box.answerLogin(auth.deviceId, !!b.allow, typeof b.device_id === "string" ? b.device_id : ""));
    }
    if (path === "/v1/devices/pending" && m === "GET") return json({ pending: await box.pendingLogin(auth.deviceId), role: auth.role, trusted: auth.trusted });
    if (path === "/v1/ws") return box.fetch(wsRequest(req, auth, "alert"));
    throw new HttpError(403, "device_replaced");
  }

  if (path === "/v1/ws") return box.fetch(wsRequest(req, auth, "active"));

  if (path === "/v1/me" && m === "GET") return json({ profile: await box.profile(me), settings: await box.settings(), device_id: auth.deviceId, restricted_until: auth.restrictedUntil });

  // Лише для автоматичних перевірок на комп'ютері (у справжньому сервері вимкнено).
  if (path === "/v1/test/code" && m === "GET" && env.TEST_HOOKS === "1") return json({ code: await box.testCode() });
  if (path === "/v1/test/shift" && m === "POST" && env.TEST_HOOKS === "1") {
    const b = await body(req);
    return json(await box.testShift(Number(b.ms ?? 0), b.account === true));
  }

  // Новий телефон, вхід ще не підтверджено: писати й читати можна, змінювати акаунт — ні.
  const guarded = ["/v1/devices/remove", "/v1/password", "/v1/me/keys", "/v1/google/link", "/v1/login/unlock", "/v1/tfa", "/v1/email/start", "/v1/email/verify", "/v1/devices/logout_others"].includes(path) && m !== "GET";
  if (guarded || (path === "/v1/me" && m === "DELETE")) requireConfirmed(auth);

  // ---------- зб. 10, пункт 8: двофакторний вхід ----------
  const tfaPaths = ["/v1/tfa", "/v1/email/start", "/v1/email/verify", "/v1/email/remove", "/v1/devices/logout_others", "/v1/password", "/v1/google/link"];
  const tfa = tfaPaths.includes(path) || (path === "/v1/me" && m === "DELETE") ? await box.tfaState(auth.deviceId)
    : { on: false, has_password: false, google: false, email: false, young: false, must_set_password: false };
  /** Друге підтвердження для важливих змін: квиток Google (того Google, що вже підключено) або код із пошти. */
  const second = async (b: Record<string, unknown>, ticketField = "ticket"): Promise<boolean> => {
    const tk = b[ticketField];
    if (typeof tk === "string" && tk) { const t = await dir(env).takeTicket(tk); return !!t && (await box.googleSub()) === t.sub; }
    if (typeof b.code === "string" && b.code) return (await box.codeCheck("second", b.code, auth.deviceId)) !== null;
    return false;
  };
  /** Телефон, доданий менш ніж 7 днів тому, не може міняти захист акаунта, коли ввімкнено двофакторний вхід. */
  const notYoung = () => { if (tfa.on && tfa.young) throw new HttpError(403, "too_new"); };
  const notifySecurity = async (what: string) => { await sys(env, me, { kind: "security", what, device: auth.deviceId, ts: Date.now() }); };

  if (path === "/v1/login/status" && m === "GET") return json({ ...(await box.waitInfo(auth.deviceId)), email_on: emailEnabled(env) });
  if (path === "/v1/tfa" && m === "GET") return json({ ...tfa, email_on: emailEnabled(env) });
  if (path === "/v1/tfa" && m === "POST") {
    const b = await body(req);
    if (!(await box.checkVerifier(b.verifier))) throw new HttpError(403, "wrong_password");
    if (b.on === true) {
      if (!tfa.has_password) throw new HttpError(400, "no_password");
      if (!tfa.google && !tfa.email) throw new HttpError(400, "no_second_factor");
      await box.setTfa(true);
      await notifySecurity("tfa_on");
    } else {
      notYoung();
      if (tfa.on && !(await second(b))) throw new HttpError(403, "need_second");
      await box.setTfa(false);
      await notifySecurity("tfa_off");
    }
    return json({ ok: true, ...(await box.tfaState(auth.deviceId)) });
  }
  if (path === "/v1/email/start" && m === "POST") {
    // Нова пошта або друге підтвердження кодом. Людина щоразу вводить адресу сама.
    const b = await body(req);
    await limit(env, `mail:${ip(req, env)}`, 20, 3600 * 1000);
    const email = cleanEmail(b.email);
    if (!emailEnabled(env) || !email) throw new HttpError(400, "bad_email");
    const h = await emailHmac(env, email);
    if (b.purpose === "second") {
      if (await box.emailMatches(h)) { const code = await box.codeStart("second", h, auth.deviceId); if (code) await sendCode(env, email, code); }
      return json({ ok: true });
    }
    if (!(await box.checkVerifier(b.verifier))) throw new HttpError(403, "wrong_password");
    notYoung();
    if (tfa.on && tfa.email && !(await second(b))) throw new HttpError(403, "need_second");
    const code = await box.codeStart("set", h, auth.deviceId);
    if (!code) throw new HttpError(429, "slow_down");
    if (!(await sendCode(env, email, code))) throw new HttpError(502, "mail_failed");
    return json({ ok: true });
  }
  if (path === "/v1/email/verify" && m === "POST") {
    const b = await body(req);
    const h = await box.codeCheck("set", String(b.code ?? ""), auth.deviceId);
    if (!h) throw new HttpError(403, "bad_code");
    await box.setEmailHmac(h);
    await notifySecurity("email_changed");
    return json({ ok: true });
  }
  if (path === "/v1/email/remove" && m === "POST") {
    const b = await body(req);
    if (!(await box.checkVerifier(b.verifier))) throw new HttpError(403, "wrong_password");
    notYoung();
    if (tfa.on && !tfa.google) throw new HttpError(400, "last_factor");
    if (tfa.on && !(await second(b))) throw new HttpError(403, "need_second");
    await box.setEmailHmac(null);
    await notifySecurity("email_removed");
    return json({ ok: true });
  }
  if (path === "/v1/devices/logout" && m === "POST") return json(await box.logout(auth.deviceId, false));
  if (path === "/v1/devices/logout_others" && m === "POST") { notYoung(); const r = await box.logout(auth.deviceId, true); await notifySecurity("logout_others"); return json(r); }
  if (tfa.on && ((path === "/v1/me" && m === "DELETE") || (path === "/v1/google/link" && m === "POST"))) notYoung();

  // Сервери для дзвінків: STUN завжди; TURN — якщо власник поклав ключ Cloudflare (кроки в server/windows/turn-kroky.txt).
  // Зб. 11, пункт 3: посередник — спершу Cloudflare, запасний Metered; ліміти гігабайтів за місяць.
  // 11.7: посередник лише для голосу (?kind=voice). Відео йде тільки напряму, щоб не витрачати гігабайти.
  if (path === "/v1/turn" && m === "GET") {
    if (url.searchParams.get("kind") === "voice") return json(await turnServers(env));
    return json({ ice_servers: [{ urls: ["stun:stun.cloudflare.com:3478", "stun:stun.cloudflare.com:443"] }], turn: false, turn_reason: "direct_only" });
  }
  if (path === "/v1/turn/usage" && m === "POST") {
    const b = await body(req);
    const provider = String(b.provider ?? "");
    const lim = TURN_LIMITS[provider];
    if (!lim) throw new HttpError(400, "bad_provider");
    // Один дзвінок не може дати більше 8 ГБ: захист від помилкових чи навмисних завеликих чисел.
    const bytes = Math.min(Math.max(0, Number(b.bytes) || 0), 8 * GB);
    const r = await dir(env).addTurnUsage(monthKey(), provider, bytes, lim.warn * GB, lim.stop * GB);
    if (r.crossed) await ownerNotice(env, { what: r.crossed === 1 ? "turn_warn" : "turn_stop", provider, gb: Math.round(r.bytes / GB), quota: lim.quota });
    return json({ ok: true });
  }

  if (path === "/v1/me" && m === "PUT") {
    const b = await body(req);
    const upd: Record<string, unknown> = {};
    if (b.name !== undefined) upd.name = cleanName(b.name);
    if (b.about !== undefined) upd.about = String(b.about).slice(0, 200);
    if (b.handle !== undefined) { requireConfirmed(auth); upd.handle = checkHandle(b.handle); }
    for (const k of ["who_can_write", "show_online", "searchable", "push_token", "who_can_add_group", "who_can_call"]) if (b[k] !== undefined) upd[k] = b[k];
    if (upd.name !== undefined || upd.handle !== undefined || upd.searchable !== undefined) {
      await dir(env).update(me, { name: upd.name as string | undefined, handle: upd.handle as string | undefined, searchable: upd.searchable as boolean | undefined });
    }
    return json({ settings: await box.updateSettings(upd) });
  }

  if (path === "/v1/me" && m === "DELETE") {
    // Видалення акаунта: стирається скринька, ключі, друзі, запрошення. Друзям приходить повідомлення.
    const b = (await body(req).catch(() => ({}))) as Record<string, unknown>;
    // Зб. 11, пункт 4: з двофакторним входом — пароль і друге підтвердження.
    if (tfa.on) {
      if (!(await box.checkVerifier(b.verifier))) throw new HttpError(403, "wrong_password");
      if ((tfa.google || tfa.email) && !(await second(b))) throw new HttpError(403, "need_second");
    }
    const groups: string[] = Array.isArray(b.groups) ? b.groups.map(String).slice(0, 500) : [];
    for (const gid of groups) {
      const g = grp(env, gid);
      if (await g.isMember(me)) {
        await g.remove(me, me);
        await groupEvent(env, gid, { event: "left", by: me, user: me });
      }
    }
    const { friends } = await box.wipe();
    await dir(env).removeUser(me);
    await Promise.all(friends.map(async (f) => {
      await mb(env, f).setContact(me, "deleted");
      await sys(env, f, { kind: "deleted", user: me });
    }));
    return json({ deleted: true });
  }

  if (path === "/v1/me/keys" && m === "PUT") {
    // Нові ключі після відновлення без копії. Друзі побачать, що ключ змінився.
    const b = await body(req);
    if (typeof b.ed25519 !== "string" || typeof b.curve25519 !== "string") throw new HttpError(400, "bad_keys");
    await box.setIdentityKeys(b.ed25519, b.curve25519);
    const friends = (await box.contacts()).filter((c) => c.state === "friend");
    await Promise.all(friends.map((f) => sys(env, f.user as string, { kind: "keys_changed", user: me })));
    return json({ ok: true });
  }

  if (path === "/v1/password" && m === "POST") {
    const b = await body(req);
    if (typeof b.verifier !== "string" || b.verifier.length < 40) throw new HttpError(400, "bad_verifier");
    // Зб. 10: з двофакторним входом — старий пароль і друге підтвердження. Після «Забув пароль» — один раз без них.
    if (tfa.on && tfa.has_password && !tfa.must_set_password) {
      notYoung();
      if (!(await box.checkVerifier(b.old_verifier))) throw new HttpError(403, "wrong_password");
      if (!(await second(b))) throw new HttpError(403, "need_second");
    }
    await box.setPassword(b.verifier, String(b.hint ?? ""));
    await box.passwordSet(auth.deviceId);
    if (tfa.has_password) await notifySecurity("password_changed");
    return json({ ok: true });
  }

  if (path === "/v1/google/link" && m === "POST") {
    const b = await body(req);
    // Зб. 11, пункт 4: з двофакторним входом Google не замінити без пароля і другого підтвердження
    // (старим Google — second_ticket, або кодом із пошти). Інакше вкрадений телефон міг би підмінити Google.
    if (tfa.on) {
      if (!(await box.checkVerifier(b.verifier))) throw new HttpError(403, "wrong_password");
      if ((tfa.google || tfa.email) && !(await second(b, "second_ticket"))) throw new HttpError(403, "need_second");
    }
    const t = await dir(env).takeTicket(String(b.ticket ?? ""));
    if (!t) throw new HttpError(403, "bad_ticket");
    await dir(env).update(me, { google_sub: t.sub });
    await box.updateSettings({ google_sub: t.sub });
    if (tfa.on) await notifySecurity("google_changed");
    return json({ ok: true });
  }

  if (path === "/v1/devices" && m === "GET") return json({ devices: await box.devices(), current: auth.deviceId, pending: await box.pendingLogin(auth.deviceId), restricted_until: auth.restrictedUntil, login_locked: await box.loginLocked() });
  if (path === "/v1/login/unlock" && m === "POST") return json(await box.unlockLogin());
  // Робочий довірений телефон теж може відповісти про новий вхід (наприклад, після «Ні» про інший).
  if (path === "/v1/devices/answer" && m === "POST") {
    const b = await body(req);
    return json(await box.answerLogin(auth.deviceId, !!b.allow, typeof b.device_id === "string" ? b.device_id : ""));
  }
  if (path === "/v1/devices/remove" && m === "POST") {
    const b = await body(req);
    await box.removeDevice(String(b.device_id ?? ""));
    return json({ ok: true });
  }

  // ключі
  if (path === "/v1/keys" && m === "POST") {
    const b = await body(req);
    return json(await box.uploadKeys(b.otks ?? {}, b.fallback ?? {}, !!b.replace));
  }
  if (path === "/v1/keys/count" && m === "GET") return json(await box.keyCount());
  if (path === "/v1/keys/claim" && m === "POST") {
    const b = await body(req);
    return json(await mb(env, String(b.user)).claimKey(me));
  }

  const userMatch = path.match(/^\/v1\/users\/([a-z0-9]{8,40})$/);
  if (userMatch && m === "GET") {
    const p = await mb(env, userMatch[1]).profile(me);
    if (!p) throw new HttpError(404, "no_user");
    return json({ profile: p, contact: await box.contact(userMatch[1]) });
  }

  if (path === "/v1/search" && m === "GET") {
    return json({ results: await dir(env).search(url.searchParams.get("q") ?? "") });
  }

  // запрошення: телефон надсилає лише відбиток, таємна частина посилання лишається після #
  if (path === "/v1/invites" && m === "POST") {
    const b = await body(req);
    if (typeof b.hash !== "string" || !/^[A-Za-z0-9_-]{20,64}$/.test(b.hash)) throw new HttpError(400, "bad_hash");
    if (b.kind === "group") {
      const g = grp(env, String(b.group));
      const old = await g.setInvite(me, b.hash);
      if (old.old) await dir(env).removeInvite(old.old, me);
      await dir(env).addInvite(b.hash, me, "group", String(b.group), 365, 100000);
    } else {
      await dir(env).addInvite(b.hash, me, "friend", null, 7, 1);
    }
    return json({ ok: true, days: b.kind === "group" ? 365 : 7 });
  }

  if (path === "/v1/invites/accept" && m === "POST") {
    const b = await body(req);
    const i = await dir(env).useInvite(String(b.hash ?? ""), me);
    if (i.kind === "room") return json({ kind: "room", room: i.target });
    if (i.kind === "group") {
      const g = grp(env, i.target!);
      if (await g.isMember(me)) return json({ kind: "group", group: i.target, info: await g.info() });
      const r = await g.join(me, await publicName(env, me));
      if (r === "banned") throw new HttpError(403, "banned");
      if (r === "requested") {
        // Заявку бачать адміністратори; учасником людина стане після схвалення.
        const info = await g.info();
        const admins = ((info?.members ?? []) as { user: string; role: string }[]).filter((x) => x.role !== "member").map((x) => x.user);
        await Promise.all(admins.map((u) => sys(env, u, { kind: "group", group: i.target, info, event: "request", user: me })));
        return json({ kind: "group_request", group: i.target, name: info?.name ?? "" });
      }
      await groupEvent(env, i.target!, { event: "joined", user: me });
      return json({ kind: "group", group: i.target, info: await g.info() });
    }
    if ((await mb(env, i.inviter).contact(me)) === "blocked") throw new HttpError(410, "invite_expired");
    await makeFriends(env, i.inviter, me, "invite");
    return json({ kind: "friend", user: i.inviter, name: await publicName(env, i.inviter) });
  }

  // друзі
  if (path === "/v1/friends" && m === "GET") return json({ contacts: await box.contacts() });

  if (path === "/v1/friends/request" && m === "POST") {
    const b = await body(req);
    const other = String(b.user ?? "");
    const their = await mb(env, other).contact(me);
    if (their === "blocked") return json({ ok: true });
    const otherProfile = await mb(env, other).profile(me);
    if (!otherProfile) throw new HttpError(404, "no_user");
    if (their === "requested") { await makeFriends(env, me, other, "request"); return json({ ok: true, friend: true }); }
    await box.setContact(other, "requested", otherProfile.name as string);
    await mb(env, other).setContact(me, "incoming", await publicName(env, me));
    await sys(env, other, { kind: "friend_request", user: me, name: await publicName(env, me) });
    return json({ ok: true });
  }

  if (path === "/v1/friends/respond" && m === "POST") {
    const b = await body(req);
    const other = String(b.user ?? "");
    if ((await box.contact(other)) !== "incoming") throw new HttpError(409, "no_request");
    if (b.accept) await makeFriends(env, me, other, "request");
    else { await box.setContact(other, null); await mb(env, other).setContact(me, null); }
    return json({ ok: true });
  }

  if (path === "/v1/friends/remove" && m === "POST") {
    const b = await body(req);
    const other = String(b.user ?? "");
    await box.setContact(other, null);
    if ((await mb(env, other).contact(me)) !== "blocked") await mb(env, other).setContact(me, null);
    await sys(env, other, { kind: "unfriend", user: me });
    return json({ ok: true });
  }

  if (path === "/v1/block" && m === "POST") {
    const b = await body(req);
    const other = String(b.user ?? "");
    if (b.blocked) {
      await box.setContact(other, "blocked");
      if ((await mb(env, other).contact(me)) === "friend") await mb(env, other).setContact(me, null);
    } else {
      await box.setContact(other, null);
    }
    return json({ ok: true });
  }

  if (path === "/v1/report" && m === "POST") {
    const b = await body(req);
    await dir(env).report(me, String(b.user ?? ""), String(b.reason ?? ""));
    return json({ ok: true });
  }

  // повідомлення
  if (path === "/v1/send" && m === "POST") {
    const b = await body(req);
    const list: any[] = Array.isArray(b.messages) ? b.messages : [b];
    if (list.length > 50) throw new HttpError(400, "too_many");
    const results = [];
    for (const x of list) {
      if (typeof x.id !== "string" || x.id.length > 64 || typeof x.body !== "string" || x.body.length > 256 * 1024) throw new HttpError(400, "bad_message");
      const type = Number(x.type);
      if (![0, 1].includes(type)) throw new HttpError(400, "bad_type");
      const r = await mb(env, String(x.to)).deliver({ id: x.id, sender: me, type, body: x.body });
      results.push({ id: x.id, to: x.to, ...r });
    }
    return json({ results });
  }

  if (path === "/v1/inbox" && m === "GET") return json({ messages: await box.inbox(Number(url.searchParams.get("limit") ?? 100)) });
  // 7.4: один запит замість двох — підтвердити отримане минулого разу і забрати нове.
  if (path === "/v1/inbox" && m === "POST") {
    const b = await body(req);
    const seqs = (Array.isArray(b.ack) ? b.ack : []).map(Number).filter((x: number) => Number.isFinite(x));
    if (seqs.length) await box.ack(seqs);
    await box.noteCaps(Array.isArray(b.caps) ? b.caps.map(String) : []);
    return json({ messages: await box.inbox(Number(b.limit ?? 100)), acked: seqs.length });
  }

  if (path === "/v1/ack" && m === "POST") {
    const b = await body(req);
    return json(await box.ack((b.seqs ?? []).map(Number)));
  }

  // групи
  if (path === "/v1/groups" && m === "POST") {
    const b = await body(req);
    const id = randomId(16);
    const g = grp(env, id);
    await g.create(id, me, await publicName(env, me), cleanName(b.name, 100));
    if (b.channel === true) await g.setChannel(true);
    const members: string[] = Array.isArray(b.members) ? b.members.slice(0, 199).map(String) : [];
    const contacts = new Map((await box.contacts()).map((c) => [c.user as string, c]));
    const add = (await allowGroupAdd(env, members.filter((u) => contacts.get(u)?.state === "friend"))).map((u) => ({ id: u, name: (contacts.get(u)!.name as string) ?? "" }));
    if (add.length) await g.add(me, add);
    await groupEvent(env, id, { event: "created", by: me });
    return json({ group: id, info: await g.info() });
  }

  const gm = path.match(/^\/v1\/groups\/([a-z0-9]{8,40})(\/[a-z]+)?$/);
  if (gm) {
    const gid = gm[1];
    const action = gm[2] ?? "";
    // 14: кімната коридору має id «коридор + 0 + 8 знаків»; її чат живе в об'єкті коридору.
    const sub = gid.match(/^([a-z2-9]{16})0[a-z2-9]{8}$/);
    const g = grp(env, sub ? sub[1] : gid);
    if (!(await g.isMember(me))) throw new HttpError(403, "not_member");
    // 12: кімната живе в тому самому об'єкті, але через /groups доступні лише чат кімнати (Megolm) і його ключі.
    // Так сервер не віддає звичайним учасникам справжніх імен інших людей.
    const isRoom = await g.isRoom();
    if (sub && !isRoom) throw new HttpError(404, "not_found");
    if (isRoom && !(m === "POST" && (action === "/send" || action === "/key"))) throw new HttpError(404, "not_found");
    const b = isRoom ? await body(req) : {};
    if (isRoom) {
      // 14: чат кімнати бачать лише ті, хто має в неї доступ (з паролем — хто його ввів). Перевіряє сервер.
      const allowed = await g.roomChatIds(gid);
      if (!allowed || !allowed.includes(me)) throw new HttpError(403, "no_access");
      if (typeof b.id !== "string" || b.id.length > 64 || typeof b.body !== "string" || b.body.length > (action === "/send" ? 256 : 64) * 1024) throw new HttpError(400, "bad_message");
      if (action === "/send") {
        await g.checkSend(me);
        const ids = allowed.filter((u) => u !== me);
        const msg = { id: b.id, sender: me, type: 10, body: b.body, group: gid } as Incoming;
        await Promise.all(ids.map((u) => mb(env, u).deliver(msg)));
        return json({ ok: true, delivered: ids.length });
      }
      const to = String(b.to ?? "");
      if (!allowed.includes(to)) throw new HttpError(403, "not_member");
      const type = Number(b.type);
      if (![0, 1].includes(type)) throw new HttpError(400, "bad_type");
      return json(await mb(env, to).deliver({ id: b.id, sender: me, type, body: b.body, group: gid }));
    }
    if (action === "" && m === "GET") return json({ info: await g.info() });
    const b2 = m === "GET" ? {} : await body(req);
    if (action === "/send" && m === "POST") {
      if (!(await g.canSend(me, b2.comment === true))) throw new HttpError(403, "read_only");
      await g.checkSend(me);
      if (typeof b2.id !== "string" || b2.id.length > 64 || typeof b2.body !== "string" || b2.body.length > 256 * 1024) throw new HttpError(400, "bad_message");
      const ids = (await g.memberIds()).filter((u) => u !== me);
      const msg = { id: b2.id, sender: me, type: 10, body: b2.body, group: gid } as Incoming;
      if (b2.store === true && b2.comment !== true && (await g.isChannel())) {
        // 5.2: допис каналу — один раз на сервері; підписникам лише короткий знак, стара програма отримує повний.
        await g.storePost(b2.id, me, b2.body);
        const notice = { id: b2.id, sender: me, type: 11, body: "", group: gid } as Incoming;
        const need = await Promise.all(ids.map(async (u) => ((await mb(env, u).deliverPost(notice)) ? null : u)));
        const full = need.filter((u): u is string => u !== null);
        await Promise.all(full.map((u) => mb(env, u).deliver(msg)));
        return json({ ok: true, delivered: ids.length, stored: true, full: full.length });
      }
      await Promise.all(ids.map((u) => mb(env, u).deliver(msg)));
      return json({ ok: true, delivered: ids.length });
    }
    if (action === "/key" && m === "POST") {
      // Ключ групи для одного учасника, зашифрований Olm. Учасники можуть не бути друзями.
      const to = String(b2.to ?? "");
      if (!(await g.isMember(to))) throw new HttpError(403, "not_member");
      if (typeof b2.id !== "string" || b2.id.length > 64 || typeof b2.body !== "string" || b2.body.length > 64 * 1024) throw new HttpError(400, "bad_message");
      const type = Number(b2.type);
      if (![0, 1].includes(type)) throw new HttpError(400, "bad_type");
      return json(await mb(env, to).deliver({ id: b2.id, sender: me, type, body: b2.body, group: gid }));
    }
    if (action === "/add" && m === "POST") {
      const contacts = new Map((await box.contacts()).map((c) => [c.user as string, c]));
      const add = (await allowGroupAdd(env, (b2.users ?? []).map(String).filter((u: string) => contacts.get(u)?.state === "friend"))).map((u: string) => ({ id: u, name: (contacts.get(u)!.name as string) ?? "" }));
      await g.add(me, add);
      await groupEvent(env, gid, { event: "added", by: me, users: add.map((a: { id: string }) => a.id) });
      return json({ info: await g.info() });
    }
    if (action === "/remove" && m === "POST") {
      const user = String(b2.user ?? me);
      await g.remove(me, user);
      await groupEvent(env, gid, { event: user === me ? "left" : "removed", by: me, user }, [user]);
      return json({ info: await g.info() });
    }
    if (action === "/role" && m === "POST") {
      await g.setRole(me, String(b2.user), b2.role as Role);
      await groupEvent(env, gid, { event: "role", by: me, user: b2.user, role: b2.role });
      return json({ info: await g.info() });
    }
    if (action === "/rights" && m === "POST") {
      // 6.2: права адміністратора (лише власник).
      await g.setRights(me, String(b2.user ?? ""), cleanFlags(b2.rights, ["info", "members", "links", "admins", "delete", "pin"]));
      await groupEvent(env, gid, { event: "updated", by: me });
      return json({ info: await g.info() });
    }
    if (action === "/mperms" && m === "POST") {
      // 6.2: обмеження окремого учасника.
      await g.setMemberPerms(me, String(b2.user ?? ""), cleanFlags(b2.perms, ["m_text", "m_voice", "m_media", "m_files", "m_links", "m_polls", "m_react"]));
      await groupEvent(env, gid, { event: "updated", by: me });
      return json({ info: await g.info() });
    }
    if (action === "/requests" && m === "GET") return json({ requests: await g.requestList(me) });
    if (action === "/answer" && m === "POST") {
      const user = String(b2.user ?? "");
      const ok = await g.answerRequest(me, user, !!b2.ok);
      if (ok) await groupEvent(env, gid, { event: "approved", by: me, user }, [user]);
      else await groupEvent(env, gid, { event: "declined_silent", by: me }, []);
      return json({ info: await g.info() });
    }
    if (action === "/ban" && m === "POST") {
      const user = String(b2.user ?? "");
      const on = b2.on !== false;
      await g.ban(me, user, on, Math.max(0, Math.min(24 * 365, Number(b2.hours) || 0)));
      await groupEvent(env, gid, { event: on ? "banned" : "unbanned", by: me, user }, on ? [user] : []);
      return json({ info: await g.info() });
    }
    if (action === "/bans" && m === "GET") return json({ bans: await g.banList(me) });
    if (action === "/links" && m === "GET") {
      const list = await g.links(me);
      const out = [];
      for (const l of list) { const i = await dir(env).inviteUses(l.hash); out.push({ hash: l.hash, name: l.name, expires: l.expires, max: l.max, by: l.by, uses: i?.uses ?? 0, valid: i?.valid ?? false }); }
      return json({ links: out });
    }
    if (action === "/links" && m === "POST") {
      if (typeof b2.hash !== "string" || !/^[A-Za-z0-9_-]{20,64}$/.test(b2.hash)) throw new HttpError(400, "bad_hash");
      const days = Math.max(1, Math.min(365, Number(b2.days) || 7));
      const max = Math.max(1, Math.min(100000, Number(b2.max) || 100000));
      await g.addLink(me, b2.hash, cleanName(String(b2.name ?? ""), 40) || "Посилання", Date.now() + days * 86400_000, max);
      await dir(env).addInvite(b2.hash, me, "group", gid, days, max);
      return json({ ok: true });
    }
    if (action === "/unlink" && m === "POST") {
      const hash = String(b2.hash ?? "");
      await g.removeLink(me, hash);
      await dir(env).removeInviteAny(hash);
      return json({ ok: true });
    }
    if (action === "/posts" && m === "GET") {
      const after = Math.max(0, Number(url.searchParams.get("after") ?? 0) || 0);
      return json({ posts: await g.posts(me, after, Number(url.searchParams.get("limit") ?? 100) || 100) });
    }
    if (action === "/seen" && m === "POST") { await g.seen(me, Array.isArray(b2.posts) ? b2.posts.map(String) : []); return json({ ok: true }); }
    if (action === "/views" && m === "POST") return json({ views: await g.viewCounts(me, Array.isArray(b2.posts) ? b2.posts.map(String) : []) });
    if (action === "/log" && m === "GET") return json({ log: await g.adminLog(me) });
    if (action === "/update" && m === "POST") {
      const p: { name?: string; about?: string; only_admins_write?: boolean; slow?: number; approve?: boolean; members_add?: boolean; members_pin?: boolean; comments?: boolean; perms?: string } = {};
      if (b2.perms !== undefined) p.perms = cleanPerms(b2.perms);
      if (b2.comments !== undefined) p.comments = !!b2.comments;
      if (b2.name !== undefined) p.name = cleanName(b2.name, 100);
      if (b2.about !== undefined) p.about = String(b2.about);
      if (b2.only_admins_write !== undefined) p.only_admins_write = !!b2.only_admins_write;
      if (b2.slow !== undefined) p.slow = Number(b2.slow) || 0;
      if (b2.approve !== undefined) p.approve = !!b2.approve;
      if (b2.members_add !== undefined) p.members_add = !!b2.members_add;
      if (b2.members_pin !== undefined) p.members_pin = !!b2.members_pin;
      await g.update(me, p);
      await groupEvent(env, gid, { event: "updated", by: me });
      return json({ info: await g.info() });
    }
    if (action === "/uninvite" && m === "POST") {
      const old = await g.setInvite(me, null);
      if (old.old) await dir(env).removeInvite(old.old, me);
      return json({ ok: true });
    }
    throw new HttpError(404, "not_found");
  }


  // ---------------------------------------------------------------- 12: кімнати «Вітальні»
  if (path === "/v1/rooms" && m === "GET") {
    const out = [];
    for (const id of await myRooms(box)) {
      // 15: помилка — не «кімнати немає». Прибираємо зі списку, лише коли сервер точно відповів, що людини там немає.
      const r = await steady(() => grp(env, id).roomSummary(me));
      if (r) out.push(r); else await box.roomDrop(id);
    }
    return json({ rooms: out, own: (await box.ownRooms())[0] ?? null, max_people: MAX_ROOM_PEOPLE });
  }

  if (path === "/v1/rooms" && m === "POST") {
    const b = await body(req);
    if ((await box.ownRooms()).length >= MAX_OWN_ROOMS) throw new HttpError(409, "own_room_exists");
    const name = cleanName(b.name, 60);
    if (!name) throw new HttpError(400, "bad_name");
    const myName = await publicName(env, me);
    const nick = cleanName(b.nick, 40) || myName;
    const id = randomId(16);
    await grp(env, id).roomCreate(id, me, myName, nick, name);
    await box.setOwnRoom(id);
    await box.roomAdd(id);
    return json({ room: id, info: await roomInfoFor(env, id, me) });
  }

  if ((path === "/v1/rooms/join" || path === "/v1/halls/join") && m === "POST") {
    const fresh = path === "/v1/halls/join";
    // Людина відкрила посилання кімнати і натиснула «Приєднатися». Дозвіл потрібен один раз.
    const b = await body(req);
    const i = await dir(env).invite(String(b.hash ?? ""));
    if (!i || i.kind !== "room" || !i.valid) throw new HttpError(410, "invite_expired");
    const g = grp(env, i.target!);
    const myName = await publicName(env, me);
    const nick = cleanName(b.nick, 40) || myName;
    const r = await g.roomJoin(me, myName, nick);
    if (r === "banned") throw new HttpError(403, "banned");
    if (r === "full") throw new HttpError(409, "room_full");
    if (r === "nick_taken") throw new HttpError(409, "nick_taken");
    if (r === "member") { await box.roomAdd(i.target!); return json({ state: "member", room: i.target, info: fresh ? await hallInfoFor(env, i.target!, me) : await roomInfoFor(env, i.target!, me) }); }
    await dir(env).useInvite(String(b.hash), me);
    const s = await g.roomSummary(i.inviter);
    await sys(env, s?.owner ?? i.inviter, { kind: "room_request", room: i.target, name: s?.name ?? "", hall: (await g.info())?.name ?? "", user: me, nick, user_name: myName });
    return json({ state: "requested", room: i.target, name: s?.name ?? "" });
  }


  // ---------------------------------------------------------------- 14: коридори «Вітальні»
  // Старі шляхи /v1/rooms/... лишаються для програм 12 і 13 (вони бачать першу кімнату коридору).
  if (path === "/v1/halls" && m === "GET") {
    const out: unknown[] = [], failed: string[] = [];
    for (const id of await myRooms(box)) {
      // 15: короткий збій не має прибирати кімнату назавжди: програма лишає її такою, як була.
      let info: unknown;
      try { info = await steady(() => hallInfoFor(env, id, me)); } catch (e) { console.log("halls", id, String(e)); failed.push(id); continue; }
      if (info) out.push(info); else await box.roomDrop(id);
    }
    return json({ halls: out, failed, own: (await box.ownRooms())[0] ?? null, limits: hallLimits() });
  }

  if (path === "/v1/halls" && m === "POST") {
    const b = await body(req);
    if ((await box.ownRooms()).length >= MAX_OWN_ROOMS) throw new HttpError(409, "own_hall_exists");
    const name = cleanName(b.name, 60);
    const room = cleanName(b.room, 60) || name;
    if (!name) throw new HttpError(400, "bad_name");
    const myName = await publicName(env, me);
    const nick = cleanName(b.nick, 40) || myName;
    const id = randomId(16);
    await grp(env, id).roomCreate(id, me, myName, nick, name, room);
    await box.setOwnRoom(id);
    await box.roomAdd(id);
    return json({ hall: id, info: await hallInfoFor(env, id, me) });
  }

  const hm = path.match(/^\/v1\/halls\/([a-z2-9]{16})(?:\/rooms\/([a-z2-9]{16}(?:0[a-z2-9]{8})?))?(\/[a-z]+)?$/);
  if (hm) {
    const hid = hm[1];
    const room = hm[2] ?? null;
    const action = hm[3] ?? "";
    const g = grp(env, hid);
    if (!(await g.isRoom())) throw new HttpError(404, "no_room");
    if (!(await g.isMember(me))) { if (await g.roomIsBanned(me)) await box.roomDrop(hid); throw new HttpError(403, "not_member"); }
    const info = async () => json({ info: await hallInfoFor(env, hid, me) });
    const changed = async (extra: Record<string, unknown> = {}) => { await g.roomBroadcast({ kind: "room_changed", room: hid, ...extra }); };
    if (action === "" && m === "GET" && !room) {
      // 15: кімната випала зі списку через збій, а людина досі прийнята — повернути.
      if (url.searchParams.get("restore") === "1") {
        await box.roomAdd(hid);
        if ((await g.roomSummary(me))?.owner === me && !(await box.ownRooms()).length) await box.setOwnRoom(hid);
      }
      return info();
    }
    const b = m === "GET" ? {} : await body(req);

    if (room) {
      // ---------- дії з однією кімнатою
      if (action === "/enter" && m === "POST") {
        const pw = b.password === undefined || b.password === null ? null : String(b.password);
        const r = await g.roomEnter(me, room, pw);
        if (r.result !== "ok") return json({ result: r.result, wait: r.wait ?? 0 });
        if (r.prev !== room) {
          if (r.prev) await g.presence("leave", me, r.prev);
          await g.presence("enter", me, room);
        }
        return json({ result: "ok", where: r.where, info: await hallInfoFor(env, hid, me) });
      }
      if (action === "/olm" && m === "POST") {
        // Сигнал з'єднання людині в кімнаті. Обоє мають бути прийняті й мати доступ до цієї кімнати (з паролем — хто ввів).
        const to = String(b.to ?? "");
        const allowed = await g.roomChatIds(room);
        if (!allowed || !allowed.includes(me) || !allowed.includes(to) || to === me) throw new HttpError(403, "no_access");
        if (typeof b.id !== "string" || b.id.length > 64 || typeof b.body !== "string" || b.body.length > 64 * 1024) throw new HttpError(400, "bad_message");
        const type = Number(b.type);
        if (![0, 1].includes(type)) throw new HttpError(400, "bad_type");
        return json(await mb(env, to).deliver({ id: b.id, sender: me, type, body: b.body, group: room }));
      }
      if (action === "/edit" && m === "POST") {
        const name = b.name === undefined ? null : cleanName(b.name, 60) || null;
        const cap = b.cap === undefined ? null : Number(b.cap);
        const pw = b.password === undefined ? undefined : b.password === null ? null : String(b.password);
        await g.roomEdit(me, room, name, cap, pw);
        await changed({ event: pw !== undefined ? "password" : "room", sub: room });
        return info();
      }
      if (action === "/delete" && m === "POST") {
        const r = await g.roomDelete(me, room);
        for (const u of r.inside) await sys(env, u, { kind: "room_gone", room: hid, sub: room, name: r.name });
        await changed({ event: "room_deleted", sub: room, name: r.name });
        return info();
      }
      if (action === "/order" && m === "POST") { await g.roomOrder(me, room, Number(b.dir ?? 1)); await changed(); return info(); }
      if (action === "/playing" && m === "POST") {
        let p: Record<string, unknown> | null = null;
        if (b.type === "radio") {
          const url = String(b.url ?? "");
          if (!/^https?:\/\/[^\s]{3,1000}$/.test(url)) throw new HttpError(400, "bad_url");
          p = { type: "radio", url, title: cleanName(b.title, 100) };
        } else if (b.type === "music") p = { type: "music", title: cleanName(b.title, 200) };
        await g.roomSetPlaying(me, p, room);
        await changed({ event: "playing", sub: room });
        return info();
      }
      if (action === "/out" && m === "POST") {
        const user = String(b.user ?? "");
        if (await g.roomKickOut(me, room, user)) {
          await sys(env, user, { kind: "room_out", room: hid, sub: room, name: await g.roomName(room) });
          await g.presence("leave", user, room);
        }
        return info();
      }
      if (action === "/move" && m === "POST") {
        const user = String(b.user ?? "");
        const r = await g.roomMove(me, user, room);
        if (r === "full") throw new HttpError(409, "room_full");
        if (r === "ok") await sys(env, user, { kind: "room_move", room: hid, sub: room, name: await g.roomName(room) });
        return info();
      }
      if (action === "/callall" && m === "POST") {
        const who = await g.roomCallAll(me, room);
        await g.roomBroadcast({ kind: "room_call", room: hid, sub: room, name: await g.roomName(room), nick: await g.roomNick(me) }, who);
        return json({ called: who.length });
      }
      throw new HttpError(404, "not_found");
    }

    // ---------- дії з коридором
    if (action === "/addroom" && m === "POST") {
      const name = cleanName(b.name, 60);
      if (!name) throw new HttpError(400, "bad_name");
      const id = await g.roomAdd(me, name, Number(b.cap ?? 0), b.password === undefined || b.password === null ? null : String(b.password), b.suffix);
      await changed({ event: "room_added", sub: id });
      return json({ room: id, info: await hallInfoFor(env, hid, me) });
    }
    if (action === "/ping" && m === "POST") return json(await g.roomPing(me));
    if (action === "/exit" && m === "POST") {
      const prev = await g.roomExit(me);
      if (prev) await g.presence("leave", me, prev);
      return json({ ok: true });
    }
    if (action === "/testage" && m === "POST" && env.TEST_HOOKS === "1") { await g.roomTestAge(String(b.user ?? me), Number(b.ms ?? 0)); return json({ ok: true }); }
    if (action === "/name" && m === "POST") {
      const name = cleanName(b.name, 60);
      if (!name) throw new HttpError(400, "bad_name");
      await g.hallSetName(me, name);
      await changed();
      return info();
    }
    if (action === "/maker" && m === "POST") { await g.roomSetMaker(me, String(b.user ?? ""), !!b.on); await changed(); return info(); }
    // Решта (псевдонім, запрошення, запити, видалення людей, дошка, вийти, видалити коридор) — ті самі, що й у старих шляхах.
    return roomsLegacy(req, env, me, box, hid, action, b);
  }
  const rm = path.match(/^\/v1\/rooms\/([a-z0-9]{8,40})(\/[a-z]+)?$/);
  if (rm) {
    const rid = rm[1];
    const action = rm[2] ?? "";
    const g = grp(env, rid);
    if (!(await g.isRoom())) throw new HttpError(404, "no_room");
    if (!(await g.isMember(me))) { if (await g.roomIsBanned(me)) await box.roomDrop(rid); throw new HttpError(403, "not_member"); }
    if (action === "" && m === "GET") return json({ info: await roomInfoFor(env, rid, me) });
    return roomsLegacy(req, env, me, box, rid, action, m === "GET" ? {} : await body(req), false);
  }

  // зашифровані файли
  if (path === "/v1/blobs" && m === "POST") {
    const len = Number(req.headers.get("content-length") ?? 0);
    if (!req.body) throw new HttpError(400, "no_body");
    const id = randomId(24);
    const r = await blob(env, id).put(me, req.body, len);
    return json({ id, ...r });
  }

  const bm = path.match(/^\/v1\/blobs\/([a-z0-9]{20,40})$/);
  if (bm && m === "GET") {
    const b = blob(env, bm[1]);
    const size = await b.size();
    if (size === null) throw new HttpError(404, "no_blob");
    const count = await b.count();
    const stream = new ReadableStream({
      async start(controller) {
        for (let i = 0; i < count; i++) {
          const c = await b.chunk(i);
          if (c) controller.enqueue(new Uint8Array(c));
        }
        controller.close();
      },
    });
    return new Response(stream, { headers: { "content-type": "application/octet-stream", "content-length": String(size) } });
  }
  if (bm && m === "DELETE") {
    await blob(env, bm[1]).remove(me);
    return json({ ok: true });
  }

  throw new HttpError(404, "not_found");
}

/**
 * Дозволи групи й каналу (розділи 4–6): що можна учасникам і в коментарях. Лише відомі ключі і прості значення.
 * Вміст повідомлень зашифрований, тож сервер дозволи лише зберігає; ховають кнопки і не показують заборонене програми.
 */
const PERM_KEYS = new Set([
  "m_text", "m_voice", "m_media", "m_files", "m_links", "m_polls", "m_react", "m_topics", "m_share",
  "c_text", "c_voice", "c_media", "c_files", "c_links", "c_react", "c_who",
  "views", "sign", "new_links_h", "history",
]);
/** 6.2: лише відомі ключі і лише false (заборонено); true не зберігаємо — це і так типово. */
function cleanFlags(v: unknown, keys: string[]): string {
  let o: unknown = v;
  if (typeof v === "string") { try { o = JSON.parse(v); } catch { o = {}; } }
  const out: Record<string, boolean> = {};
  if (o && typeof o === "object") for (const k of keys) if ((o as Record<string, unknown>)[k] === false) out[k] = false;
  return JSON.stringify(out);
}

function cleanPerms(v: unknown): string {
  const out: Record<string, boolean | number | string> = {};
  if (v && typeof v === "object") {
    for (const [k, x] of Object.entries(v as Record<string, unknown>)) {
      if (!PERM_KEYS.has(k)) continue;
      if (typeof x === "boolean") out[k] = x;
      else if (typeof x === "number" && Number.isFinite(x)) out[k] = Math.max(0, Math.min(10000, Math.floor(x)));
      else if (typeof x === "string" && /^[a-z_]{1,20}$/.test(x)) out[k] = x;
    }
  }
  return JSON.stringify(out);
}

export default {
  async fetch(req: Request, env: Env): Promise<Response> {
    const url = new URL(req.url);
    try {
      if (url.pathname.startsWith("/v1/")) return await handleApi(req, env, url);
      if (url.pathname === "/i" || url.pathname === "/i/") return new Response(landingPage(env), { headers: { "content-type": "text/html; charset=utf-8" } });
      if (url.pathname === "/g" || url.pathname === "/g/") return new Response(landingPage(env, true), { headers: { "content-type": "text/html; charset=utf-8" } });
      if (url.pathname === "/k" || url.pathname === "/k/") return new Response(landingPage(env, false, true), { headers: { "content-type": "text/html; charset=utf-8" } });
      if (url.pathname === "/privacy") return new Response(privacyPage(), { headers: { "content-type": "text/html; charset=utf-8" } });
      if (url.pathname === "/.well-known/assetlinks.json") {
        const fp = env.APK_CERT_SHA256;
        return json(fp ? [{ relation: ["delegate_permission/common.handle_all_urls"], target: { namespace: "android_app", package_name: "ua.lastivka.app", sha256_cert_fingerprints: [fp] } }] : []);
      }
      if (url.pathname === "/") return new Response(homePage(env), { headers: { "content-type": "text/html; charset=utf-8" } });
      return new Response("Не знайдено", { status: 404 });
    } catch (e) {
      if (e instanceof HttpError) return json({ error: e.code, detail: e.detail }, e.status);
      // Помилки з Durable Object приходять як звичайні Error з тим самим текстом.
      const msg = (e as Error)?.message ?? "";
      const known = msg.match(/^(slow_down|not_trusted|no_user|not_allowed|no_keys|exists|locked|wrong_password|no_password|handle_taken|google_taken|invite_expired|own_invite|too_many_invites|not_admin|not_owner|owner|bad_role|group_full|too_big|not_member|no_blob|read_only|too_new|no_right|not_admin_target|not_member_target|no_second_factor|google_full|bad_ticket|too_often|nick_taken|board_full|bad_op|bad_name|rooms_full|bad_password|bad_cap|no_room|bad_user|no_access|update_required|own_hall_exists|room_full)$/);
      if (known) {
        const status: Record<string, number> = { slow_down: 429, not_trusted: 403, no_user: 404, no_blob: 404, not_allowed: 403, wrong_password: 403, no_password: 403, not_admin: 403, not_owner: 403, owner: 403, not_member: 403, read_only: 403, locked: 429, too_many_invites: 429, too_big: 413, invite_expired: 410, too_new: 403, no_right: 403, not_admin_target: 400, not_member_target: 400, no_second_factor: 403, google_full: 409, bad_ticket: 403, too_often: 429, nick_taken: 409, board_full: 409, bad_op: 400, bad_name: 400, rooms_full: 409, bad_password: 400, bad_cap: 400, no_room: 404, bad_user: 400, no_access: 403, update_required: 403, own_hall_exists: 409, room_full: 409 };
        return json({ error: msg }, status[msg] ?? 409);
      }
      console.error(e);
      return json({ error: "server_error" }, 500);
    }
  },
};

/** Кого можна додати в групу: той, хто вибрав «ніхто», приходить лише за посиланням-запрошенням (В7). */
async function allowGroupAdd(env: Env, users: string[]): Promise<string[]> {
  const ok: string[] = [];
  for (const u of users) {
    const s = (await mb(env, u).settings()) as { who_can_add_group?: string };
    if ((s.who_can_add_group ?? "friends") !== "nobody") ok.push(u);
  }
  return ok;
}
