// Поштова скринька одного користувача: зашифровані повідомлення, ключі, друзі.
// Один Durable Object на людину. Сервер не може прочитати повідомлення:
// тут лежать лише шифротексти, і лише доти, доки телефон їх не підтвердить.

import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env";
import { DAY, HttpError, now, timingSafeEqual } from "./util";
import { sendPush } from "./push";

export interface Incoming {
  id: string; // ідентифікатор від телефона-відправника, щоб не було двох однакових
  sender: string;
  type: number; // 0 або 1 — тип повідомлення Olm, 10 — Megolm у групі, 100 — службове від сервера
  body: string;
  group?: string;
}

export interface StoredMessage extends Incoming {
  seq: number;
  ts: number;
}

const MAX_QUEUE = 5000;
const MESSAGE_TTL = 30 * DAY;

export class Mailbox extends DurableObject<Env> {
  sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.schema();
  }

  private schema() {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
      CREATE TABLE IF NOT EXISTS messages (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE, sender TEXT, type INTEGER, body TEXT, grp TEXT, ts INTEGER);
      CREATE TABLE IF NOT EXISTS otks (kid TEXT PRIMARY KEY, key TEXT, sig TEXT, fallback INTEGER DEFAULT 0);
      CREATE TABLE IF NOT EXISTS contacts (user TEXT PRIMARY KEY, state TEXT, name TEXT, ts INTEGER);
      CREATE TABLE IF NOT EXISTS devices (token_hash TEXT PRIMARY KEY, device_id TEXT, name TEXT, role TEXT, created INTEGER, last INTEGER);
      CREATE TABLE IF NOT EXISTS seen (id TEXT PRIMARY KEY, ts INTEGER);
    `);
  }

  private get(k: string): string | null {
    const r = this.sql.exec("SELECT v FROM meta WHERE k = ?", k).toArray();
    return r.length ? (r[0].v as string) : null;
  }

  private set(k: string, v: string | null) {
    if (v === null) this.sql.exec("DELETE FROM meta WHERE k = ?", k);
    else this.sql.exec("INSERT INTO meta (k, v) VALUES (?, ?) ON CONFLICT(k) DO UPDATE SET v = excluded.v", k, v);
  }

  private exists(): boolean {
    return this.get("id") !== null && this.get("deleted") === null;
  }

  // ---------- власник ----------

  async setup(p: { id: string; name: string; handle: string; ed25519: string; curve25519: string; tokenHash: string; deviceId: string; deviceName: string }) {
    if (this.get("id")) throw new HttpError(409, "exists");
    this.set("id", p.id);
    this.set("name", p.name);
    this.set("handle", p.handle);
    this.set("ed25519", p.ed25519);
    this.set("curve25519", p.curve25519);
    this.set("created", String(now()));
    this.set("who_can_write", "friends");
    this.set("show_online", "friends");
    this.set("searchable", "0");
    this.sql.exec("INSERT INTO devices VALUES (?, ?, ?, 'active', ?, ?)", p.tokenHash, p.deviceId, p.deviceName, now(), now());
  }

  /** Повертає роль пристрою: active — звичайна робота, alert — лише відповісти «Це ви?». */
  async auth(tokenHash: string): Promise<{ role: string; deviceId: string } | null> {
    if (!this.exists()) return null;
    const rows = this.sql.exec("SELECT token_hash, role, device_id FROM devices").toArray();
    for (const r of rows) {
      if (timingSafeEqual(r.token_hash as string, tokenHash)) {
        this.sql.exec("UPDATE devices SET last = ? WHERE token_hash = ?", now(), tokenHash);
        if (r.role === "active") this.set("last_seen", String(now()));
        return { role: r.role as string, deviceId: r.device_id as string };
      }
    }
    return null;
  }

  async profile(viewer: string | null) {
    if (!this.exists()) return null;
    const isFriend = viewer ? this.contactState(viewer) === "friend" : false;
    const showOnline = this.get("show_online") ?? "friends";
    const canSeeOnline = viewer === this.get("id") || showOnline === "all" || (showOnline === "friends" && isFriend);
    return {
      id: this.get("id"),
      name: this.get("name"),
      about: this.get("about") ?? "",
      handle: this.get("searchable") === "1" || viewer === this.get("id") || isFriend ? this.get("handle") : null,
      ed25519: this.get("ed25519"),
      curve25519: this.get("curve25519"),
      last_seen: canSeeOnline ? Number(this.get("last_seen") ?? 0) : null,
      online: canSeeOnline ? this.ctx.getWebSockets("active").length > 0 : null,
    };
  }

  async settings() {
    return {
      who_can_write: this.get("who_can_write"),
      show_online: this.get("show_online"),
      searchable: this.get("searchable") === "1",
      handle: this.get("handle"),
      name: this.get("name"),
      about: this.get("about") ?? "",
      has_password: this.get("login_verifier") !== null,
      hint: this.get("hint") ?? "",
      google: this.get("google_sub") !== null,
    };
  }

  async updateSettings(p: Record<string, unknown>) {
    if (typeof p.name === "string") this.set("name", p.name);
    if (typeof p.about === "string") this.set("about", p.about.slice(0, 200));
    if (p.who_can_write === "all" || p.who_can_write === "friends") this.set("who_can_write", p.who_can_write);
    if (p.show_online === "all" || p.show_online === "friends" || p.show_online === "nobody") this.set("show_online", p.show_online);
    if (typeof p.searchable === "boolean") this.set("searchable", p.searchable ? "1" : "0");
    if (typeof p.handle === "string") this.set("handle", p.handle);
    if (typeof p.push_token === "string") this.set("push_token", p.push_token || null);
    if (typeof p.google_sub === "string") this.set("google_sub", p.google_sub);
    return this.settings();
  }

  async setIdentityKeys(ed25519: string, curve25519: string) {
    this.set("ed25519", ed25519);
    this.set("curve25519", curve25519);
    this.sql.exec("DELETE FROM otks");
  }

  // ---------- головний пароль і вхід на новому телефоні ----------

  async setPassword(verifier: string, hint: string) {
    this.set("login_verifier", verifier);
    this.set("hint", hint.slice(0, 100));
    this.set("login_fails", "0");
  }

  async loginInfo() {
    if (!this.exists()) return null;
    return { has_password: this.get("login_verifier") !== null, hint: this.get("hint") ?? "", locked_until: Number(this.get("login_locked_until") ?? 0) };
  }

  /** Вхід на новому телефоні. Обмежено кількість спроб: 5 помилок — блок на годину. */
  async login(verifier: string | null, viaGoogle: boolean, tokenHash: string, deviceId: string, deviceName: string) {
    if (!this.exists()) throw new HttpError(404, "no_user");
    const locked = Number(this.get("login_locked_until") ?? 0);
    if (locked > now()) throw new HttpError(429, "locked");
    const stored = this.get("login_verifier");
    if (!stored) throw new HttpError(403, "no_password");
    if (!verifier || !timingSafeEqual(stored, verifier)) {
      const fails = Number(this.get("login_fails") ?? 0) + 1;
      this.set("login_fails", String(fails));
      if (fails >= 5) {
        this.set("login_locked_until", String(now() + 3600 * 1000));
        this.set("login_fails", "0");
      }
      throw new HttpError(403, "wrong_password");
    }
    this.set("login_fails", "0");
    // Старі робочі пристрої стають «лише для відповіді», новий стає робочим.
    const old = this.sql.exec("SELECT token_hash, device_id FROM devices WHERE role = 'active'").toArray();
    this.sql.exec("UPDATE devices SET role = 'alert' WHERE role = 'active'");
    this.sql.exec("DELETE FROM devices WHERE role = 'alert' AND created < ?", now() - 7 * DAY);
    this.sql.exec("INSERT INTO devices VALUES (?, ?, ?, 'active', ?, ?)", tokenHash, deviceId, deviceName, now(), now());
    this.set("pending_login", JSON.stringify({ device_id: deviceId, name: deviceName, ts: now(), google: viaGoogle }));
    // Сповіщення старим телефонам: «Хтось заходить у ваш акаунт. Це ви?»
    for (const ws of this.ctx.getWebSockets()) {
      try { ws.send(JSON.stringify({ t: "login_alert", device_id: deviceId, name: deviceName })); } catch { /* закритий */ }
    }
    await this.pushWake("login");
    return { profile: await this.profile(this.get("id")), old_devices: old.map((o) => o.device_id) };
  }

  async pendingLogin(): Promise<{ device_id: string; name: string; ts: number; google: boolean } | null> {
    const p = this.get("pending_login");
    return p ? JSON.parse(p) : null;
  }

  /** Відповідь зі старого телефона: так — це я, ні — заблокувати новий. */
  async answerLogin(fromDevice: string, allow: boolean) {
    const p = this.get("pending_login");
    if (!p) return { ok: true };
    const pending = JSON.parse(p);
    this.set("pending_login", null);
    if (allow) {
      this.sql.exec("DELETE FROM devices WHERE role = 'alert'");
      return { ok: true };
    }
    this.sql.exec("DELETE FROM devices WHERE device_id = ? AND role = 'active'", pending.device_id);
    this.sql.exec("UPDATE devices SET role = 'active' WHERE device_id = ?", fromDevice);
    this.set("login_locked_until", String(now() + DAY));
    return { ok: true, blocked: pending.device_id };
  }

  async devices() {
    return this.sql.exec("SELECT device_id, name, role, created, last FROM devices ORDER BY created").toArray();
  }

  async removeDevice(deviceId: string) {
    this.sql.exec("DELETE FROM devices WHERE device_id = ? AND role != 'active'", deviceId);
  }

  // ---------- ключі ----------

  async uploadKeys(otks: Record<string, { key: string; sig: string }>, fallback: Record<string, { key: string; sig: string }>, replace = false) {
    if (replace) this.sql.exec("DELETE FROM otks");
    let n = 0;
    for (const [kid, k] of Object.entries(otks ?? {})) {
      if (n++ > 100) break;
      this.sql.exec("INSERT OR IGNORE INTO otks (kid, key, sig, fallback) VALUES (?, ?, ?, 0)", kid, k.key, k.sig);
    }
    const fb = Object.entries(fallback ?? {});
    if (fb.length) {
      this.sql.exec("DELETE FROM otks WHERE fallback = 1");
      const [kid, k] = fb[0];
      this.sql.exec("INSERT OR REPLACE INTO otks (kid, key, sig, fallback) VALUES (?, ?, ?, 1)", kid, k.key, k.sig);
    }
    return this.keyCount();
  }

  async keyCount() {
    const r = this.sql.exec("SELECT COUNT(*) AS n FROM otks WHERE fallback = 0").one();
    return { count: r.n as number };
  }

  /** Видає один одноразовий ключ і більше його не видає. Якщо скінчилися, видає запасний. */
  async claimKey(by: string) {
    if (!this.exists()) throw new HttpError(404, "no_user");
    if (this.contactState(by) === "blocked") throw new HttpError(403, "not_allowed");
    const rows = this.sql.exec("SELECT kid, key, sig, fallback FROM otks ORDER BY fallback ASC, kid LIMIT 1").toArray();
    if (!rows.length) throw new HttpError(409, "no_keys");
    const r = rows[0];
    if (!r.fallback) this.sql.exec("DELETE FROM otks WHERE kid = ?", r.kid);
    return { ed25519: this.get("ed25519"), curve25519: this.get("curve25519"), otk: { key: r.key, sig: r.sig } };
  }

  // ---------- друзі ----------

  private contactState(user: string): string | null {
    const r = this.sql.exec("SELECT state FROM contacts WHERE user = ?", user).toArray();
    return r.length ? (r[0].state as string) : null;
  }

  async contact(user: string) {
    return this.contactState(user);
  }

  async setContact(user: string, state: string | null, name = "") {
    if (state === null) this.sql.exec("DELETE FROM contacts WHERE user = ?", user);
    else this.sql.exec(
      "INSERT INTO contacts (user, state, name, ts) VALUES (?, ?, ?, ?) ON CONFLICT(user) DO UPDATE SET state = excluded.state, name = CASE WHEN excluded.name != '' THEN excluded.name ELSE contacts.name END, ts = excluded.ts",
      user, state, name, now());
  }

  async contacts() {
    return this.sql.exec("SELECT user, state, name, ts FROM contacts ORDER BY ts").toArray();
  }

  // ---------- повідомлення ----------

  /** Приймає зашифроване повідомлення. Повторне з тим самим id не дублюється. */
  async deliver(m: Incoming, system = false): Promise<{ stored: boolean; reason?: string }> {
    if (!this.exists()) return { stored: false, reason: "gone" };
    if (!system) {
      const st = this.contactState(m.sender);
      if (st === "blocked") return { stored: true }; // відправник не дізнається, що його заблоковано
      const policy = this.get("who_can_write") ?? "friends";
      if (!m.group && policy === "friends" && st !== "friend") return { stored: false, reason: "not_allowed" };
    }
    const dupKey = `${m.sender}:${m.id}`;
    const dup = this.sql.exec("SELECT 1 FROM seen WHERE id = ?", dupKey).toArray();
    if (dup.length) return { stored: true };
    const count = this.sql.exec("SELECT COUNT(*) AS n FROM messages").one().n as number;
    if (count >= MAX_QUEUE) return { stored: false, reason: "full" };
    this.sql.exec("INSERT OR IGNORE INTO messages (id, sender, type, body, grp, ts) VALUES (?, ?, ?, ?, ?, ?)",
      dupKey, m.sender, m.type, m.body, m.group ?? null, now());
    this.sql.exec("INSERT OR REPLACE INTO seen (id, ts) VALUES (?, ?)", dupKey, now());
    await this.wake();
    return { stored: true };
  }

  async inbox(limit = 100) {
    const rows = this.sql.exec("SELECT seq, id, sender, type, body, grp, ts FROM messages ORDER BY seq LIMIT ?", Math.min(limit, 200)).toArray();
    return rows.map((r) => ({
      seq: r.seq, id: (r.id as string).slice((r.sender as string).length + 1), sender: r.sender, type: r.type, body: r.body,
      group: r.grp ?? undefined, ts: r.ts,
    }));
  }

  /** Телефон підтвердив: повідомлення збережене в нього, тут його можна стерти. */
  async ack(seqs: number[]) {
    for (const s of seqs.slice(0, 500)) this.sql.exec("DELETE FROM messages WHERE seq = ?", s);
    return { left: this.sql.exec("SELECT COUNT(*) AS n FROM messages").one().n };
  }

  private async wake() {
    const sockets = this.ctx.getWebSockets("active");
    for (const ws of sockets) {
      try { ws.send('{"t":"new"}'); } catch { /* закритий */ }
    }
    if (!sockets.length) await this.pushWake("new");
    await this.ensureAlarm();
  }

  private async pushWake(kind: string) {
    const token = this.get("push_token");
    if (token && this.env.FCM_SERVICE_ACCOUNT) {
      try { await sendPush(this.env, token, kind); } catch { /* сповіщення не обов'язкове */ }
    }
  }

  private async ensureAlarm() {
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(now() + DAY);
  }

  async alarm() {
    // Прибирання: старі повідомлення (30 днів) і записи для захисту від повторів.
    this.sql.exec("DELETE FROM messages WHERE ts < ?", now() - MESSAGE_TTL);
    this.sql.exec("DELETE FROM seen WHERE ts < ?", now() - MESSAGE_TTL);
    if (this.exists()) await this.ctx.storage.setAlarm(now() + DAY);
  }

  // ---------- зв'язок у реальному часі ----------

  async fetch(request: Request): Promise<Response> {
    const role = request.headers.get("x-lastivka-role") ?? "active";
    if (request.headers.get("upgrade") !== "websocket") return new Response("expected websocket", { status: 426 });
    const pair = new WebSocketPair();
    this.ctx.acceptWebSocket(pair[1], [role]);
    if (role === "alert" && this.get("pending_login")) pair[1].send(JSON.stringify({ t: "login_alert", ...JSON.parse(this.get("pending_login")!) }));
    const count = this.sql.exec("SELECT COUNT(*) AS n FROM messages").one().n as number;
    if (count > 0) pair[1].send('{"t":"new"}');
    return new Response(null, { status: 101, webSocket: pair[0] });
  }

  async webSocketMessage(ws: WebSocket, msg: string | ArrayBuffer) {
    if (msg === "ping") ws.send("pong");
  }

  async webSocketClose(ws: WebSocket) {
    try { ws.close(); } catch { /* уже закритий */ }
  }

  // ---------- видалення акаунта ----------

  async wipe() {
    const friends = this.sql.exec("SELECT user FROM contacts WHERE state = 'friend'").toArray().map((r) => r.user as string);
    for (const ws of this.ctx.getWebSockets()) {
      try { ws.close(1000, "deleted"); } catch { /* уже закритий */ }
    }
    await this.ctx.storage.deleteAlarm();
    await this.ctx.storage.deleteAll();
    this.schema(); // порожні таблиці, без жодних даних
    return { friends };
  }
}
