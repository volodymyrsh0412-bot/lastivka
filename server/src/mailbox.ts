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
/** Версія бази. Оновлення сервера лише додає стовпці й таблиці, нічого не стирає. */
const SCHEMA_VERSION = 3;
/** Скільки старий телефон може відповісти «Це ви?», рахуючи від входу на новому. */
const ALERT_KEEP = 7 * DAY;
/** Скільки новий телефон не може змінювати акаунт, якщо старий не відповів. */
const CONFIRM_WAIT = DAY;
const HOUR = 3600 * 1000;

export interface DeviceAuth { role: string; deviceId: string; trusted: boolean; restrictedUntil: number }
export interface RateLimit { key: string; n: number; windowMs: number }

export class Mailbox extends DurableObject<Env> {
  sql: SqlStorage;
  /** Скринька ще порожня: таблиць немає. Перевірка чужого токена чи імені їх не створює. */
  private fresh: boolean;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.fresh = this.sql.exec("SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'meta'").toArray().length === 0;
    if (!this.fresh) this.migrate();
  }

  /** Створює таблиці лише тоді, коли справді треба щось записати. */
  private ensure() {
    if (!this.fresh) return;
    this.schema();
    this.fresh = false;
    this.migrate();
  }

  private columns(table: string): Set<string> {
    return new Set(this.sql.exec(`PRAGMA table_info(${table})`).toArray().map((r) => r.name as string));
  }

  /** Оновлення бази поставленого сервера. Лише додає, нічого не видаляє. */
  private migrate() {
    this.schema();
    const v = Number(this.get("schema_version") ?? 1);
    if (v >= SCHEMA_VERSION) return;
    const cols = this.columns("devices");
    const add = (name: string, def: string) => { if (!cols.has(name)) this.sql.exec(`ALTER TABLE devices ADD COLUMN ${name} ${def}`); };
    add("trusted", "INTEGER DEFAULT 1");
    add("trusted_at", "INTEGER DEFAULT 0");
    add("alert_since", "INTEGER DEFAULT 0");
    add("pending_since", "INTEGER DEFAULT 0");
    add("ip", "TEXT DEFAULT ''");
    add("google", "INTEGER DEFAULT 0");
    // Зб. 10, пункт 8: як підтверджено вхід (phone, google, email, time, reset0, reset1).
    add("conf", "TEXT DEFAULT ''");
    // Старі телефони, що вже чекали відповіді, рахують 7 днів від оновлення.
    this.sql.exec("UPDATE devices SET alert_since = ? WHERE role = 'alert' AND alert_since = 0", now());
    // Старий незавершений вхід стає окремим непідтвердженим пристроєм.
    const p = this.get("pending_login");
    if (p) {
      try {
        const old = JSON.parse(p);
        this.sql.exec("UPDATE devices SET trusted = 0, pending_since = ?, google = ? WHERE device_id = ?", Number(old.ts) || now(), old.google ? 1 : 0, String(old.device_id));
      } catch { /* пошкоджений запис */ }
      this.set("pending_login", null);
    }
    // Старе блокування всього акаунта більше не потрібне: тепер рахується пара «адреса і акаунт».
    this.set("login_locked_until", null);
    this.set("login_fails", null);
    this.set("schema_version", String(SCHEMA_VERSION));
  }

  private schema() {
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
      CREATE TABLE IF NOT EXISTS messages (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE, sender TEXT, type INTEGER, body TEXT, grp TEXT, ts INTEGER);
      CREATE TABLE IF NOT EXISTS otks (kid TEXT PRIMARY KEY, key TEXT, sig TEXT, fallback INTEGER DEFAULT 0);
      CREATE TABLE IF NOT EXISTS contacts (user TEXT PRIMARY KEY, state TEXT, name TEXT, ts INTEGER);
      CREATE TABLE IF NOT EXISTS devices (token_hash TEXT PRIMARY KEY, device_id TEXT, name TEXT, role TEXT, created INTEGER, last INTEGER);
      CREATE TABLE IF NOT EXISTS seen (id TEXT PRIMARY KEY, ts INTEGER);
      CREATE TABLE IF NOT EXISTS login_fails (k TEXT PRIMARY KEY, n INTEGER, start INTEGER, until INTEGER);
      CREATE TABLE IF NOT EXISTS limits (k TEXT PRIMARY KEY, n INTEGER, start INTEGER);
    `);
  }

  private get(k: string): string | null {
    if (this.fresh) return null;
    const r = this.sql.exec("SELECT v FROM meta WHERE k = ?", k).toArray();
    return r.length ? (r[0].v as string) : null;
  }

  private set(k: string, v: string | null) {
    this.ensure();
    if (v === null) this.sql.exec("DELETE FROM meta WHERE k = ?", k);
    else this.sql.exec("INSERT INTO meta (k, v) VALUES (?, ?) ON CONFLICT(k) DO UPDATE SET v = excluded.v", k, v);
  }

  private exists(): boolean {
    return this.get("id") !== null && this.get("deleted") === null;
  }

  // ---------- власник ----------

  async setup(p: { id: string; name: string; handle: string; ed25519: string; curve25519: string; tokenHash: string; deviceId: string; deviceName: string }) {
    if (this.get("id")) throw new HttpError(409, "exists");
    this.ensure();
    this.set("id", p.id);
    this.set("name", p.name);
    this.set("handle", p.handle);
    this.set("ed25519", p.ed25519);
    this.set("curve25519", p.curve25519);
    this.set("created", String(now()));
    this.set("who_can_write", "friends");
    this.set("show_online", "friends");
    this.set("searchable", "0");
    this.sql.exec("INSERT INTO devices (token_hash, device_id, name, role, created, last, trusted, trusted_at) VALUES (?, ?, ?, 'active', ?, ?, 1, ?)",
      p.tokenHash, p.deviceId, p.deviceName, now(), now(), now());
  }

  /** Обмеження частоти для того, хто вже ввійшов: рахується тут, у скриньці, а не в спільному об'єкті. */
  private hit(l: RateLimit): boolean {
    const t = now();
    const r = this.sql.exec("SELECT n, start FROM limits WHERE k = ?", l.key).toArray();
    if (!r.length || (r[0].start as number) + l.windowMs < t) {
      this.sql.exec("INSERT OR REPLACE INTO limits (k, n, start) VALUES (?, 1, ?)", l.key, t);
      return true;
    }
    if ((r[0].n as number) >= l.n) return false;
    this.sql.exec("UPDATE limits SET n = n + 1 WHERE k = ?", l.key);
    return true;
  }

  /**
   * Повертає роль пристрою: active — звичайна робота, alert — лише відповісти «Це ви?».
   * restrictedUntil > 0: новий телефон, вхід ще не підтверджено; змінювати акаунт не можна.
   * Якщо передано limit, тут же перевіряється частота запитів (один запит замість двох).
   */
  async auth(tokenHash: string, limit?: RateLimit): Promise<DeviceAuth | null> {
    if (!this.exists()) return null;
    const rows = this.sql.exec("SELECT token_hash, role, device_id, trusted, pending_since, last, conf FROM devices").toArray();
    for (const r of rows) {
      if (timingSafeEqual(r.token_hash as string, tokenHash)) {
        let trusted = !!r.trusted;
        let pending = (r.pending_since as number) || 0;
        // Зб. 10: вхід чекає другого підтвердження. За добу без відповіді старих телефонів відкривається сам.
        if (r.role === "wait") {
          if (pending && pending + CONFIRM_WAIT <= now()) { this.confirmDevice(r.device_id as string, r.conf === "reset1" ? "reset" : "time"); return this.auth(tokenHash, limit); }
          return { role: "wait", deviceId: r.device_id as string, trusted: false, restrictedUntil: pending ? pending + CONFIRM_WAIT : 0 };
        }
        // Старий телефон не відповів за добу (наприклад, загубився): новий стає звичайним.
        if (pending && pending + CONFIRM_WAIT <= now()) {
          this.sql.exec("UPDATE devices SET trusted = 1, trusted_at = ?, pending_since = 0 WHERE token_hash = ?", now(), tokenHash);
          trusted = true; pending = 0;
        }
        // Час «був у мережі» записується не частіше ніж раз на хвилину: менше записів у базу (безкоштовний тариф).
        if (now() - ((r.last as number) || 0) > 60_000) {
          this.sql.exec("UPDATE devices SET last = ? WHERE token_hash = ?", now(), tokenHash);
          if (r.role === "active") this.set("last_seen", String(now()));
        }
        if (limit && r.role === "active" && !this.hit(limit)) throw new HttpError(429, "slow_down");
        return { role: r.role as string, deviceId: r.device_id as string, trusted, restrictedUntil: pending ? pending + CONFIRM_WAIT : 0 };
      }
    }
    return null;
  }

  /** Перевірка частоти без входу в акаунт не потрібна: її робить спільний об'єкт. */
  async rateHit(limit: RateLimit): Promise<boolean> {
    this.ensure();
    return this.hit(limit);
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

  // ---------- 12: кімнати «Вітальні», у які людину прийняли ----------

  /** Ім'я й ім'я користувача для адміністратора кімнати (лише index.ts, лише для прийнятих і тих, хто просить дозволу). */
  async roomIdentity(): Promise<{ name: string; handle: string | null }> {
    return { name: this.get("name") ?? "", handle: this.exists() ? this.get("handle") : null };
  }

  async rooms(): Promise<string[]> {
    if (!this.exists()) return [];
    try { return JSON.parse(this.get("rooms") ?? "[]") as string[]; } catch { return []; }
  }

  async roomAdd(id: string) {
    if (!this.exists()) return;
    const l = await this.rooms();
    if (!l.includes(id)) { l.push(id); this.set("rooms", JSON.stringify(l.slice(-200))); }
  }

  async roomDrop(id: string) {
    if (!this.exists()) return;
    this.set("rooms", JSON.stringify((await this.rooms()).filter((x) => x !== id)));
    if (this.get("own_room") === id) this.set("own_room", null);
  }

  /** Своя кімната (обмеження «одна своя» — у index.ts, MAX_OWN_ROOMS). */
  async ownRooms(): Promise<string[]> { const r = this.get("own_room"); return r ? [r] : []; }
  async setOwnRoom(id: string | null) { this.set("own_room", id); }

  async settings() {
    return {
      who_can_write: this.get("who_can_write"),
      show_online: this.get("show_online"),
      // Нові налаштування (0.3). Старі акаунти без них — як раніше: «друзі».
      who_can_add_group: this.get("who_can_add_group") ?? "friends",
      who_can_call: this.get("who_can_call") ?? "friends",
      searchable: this.get("searchable") === "1",
      handle: this.get("handle"),
      name: this.get("name"),
      about: this.get("about") ?? "",
      has_password: this.get("login_verifier") !== null,
      hint: this.get("hint") ?? "",
      google: this.get("google_sub") !== null,
      // Останній сигнал через Google: коли і що відповів Google (200 — прийняв, 404 — адреса не діє, 0 — ключ сервера не підійшов).
      push_at: Number((this.get("push_last") ?? "0:0").split(":")[0]),
      push_code: Number((this.get("push_last") ?? "0:0").split(":")[1]),
    };
  }

  async updateSettings(p: Record<string, unknown>) {
    if (typeof p.name === "string") this.set("name", p.name);
    if (typeof p.about === "string") this.set("about", p.about.slice(0, 200));
    if (p.who_can_write === "all" || p.who_can_write === "friends") this.set("who_can_write", p.who_can_write);
    if (p.show_online === "all" || p.show_online === "friends" || p.show_online === "nobody") this.set("show_online", p.show_online);
    if (p.who_can_add_group === "friends" || p.who_can_add_group === "nobody") this.set("who_can_add_group", p.who_can_add_group);
    if (p.who_can_call === "friends" || p.who_can_call === "nobody") this.set("who_can_call", p.who_can_call);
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
  }

  // ---------- вхід на новому телефоні ----------
  // Помилки пароля рахуються окремо для пари «адреса і акаунт»: чужий не може закрити вхід власнику.
  // Для всього акаунта після багатьох помилок вхід лише сповільнюється.

  private failRow(k: string): { n: number; start: number; until: number } {
    const r = this.sql.exec("SELECT n, start, until FROM login_fails WHERE k = ?", k).toArray();
    if (!r.length) return { n: 0, start: now(), until: 0 };
    return { n: r[0].n as number, start: r[0].start as number, until: (r[0].until as number) || 0 };
  }

  private countFail(k: string, lockAt: number, lockMs: number) {
    let f = this.failRow(k);
    if (f.start + HOUR < now()) f = { n: 0, start: now(), until: f.until };
    f.n++;
    if (lockAt > 0 && f.n >= lockAt) { f.until = now() + lockMs; f.n = 0; f.start = now(); }
    this.sql.exec("INSERT OR REPLACE INTO login_fails (k, n, start, until) VALUES (?, ?, ?, ?)", k, f.n, f.start, f.until);
  }

  /** Затримка для всього акаунта: після 10 помилок за годину кожна наступна спроба повільніша. */
  private accountDelay(): number {
    const f = this.failRow("*");
    if (f.start + HOUR < now() || f.n <= 10) return 0;
    return Math.min(8000, (f.n - 10) * 500);
  }

  async loginInfo(ipKey = "") {
    if (!this.exists()) return null;
    const pair = ipKey ? this.failRow("ip:" + ipKey) : { until: 0 };
    const until = pair.until > now() ? pair.until : 0;
    return { has_password: this.get("login_verifier") !== null, hint: this.get("hint") ?? "", locked_until: until, slow: this.accountDelay() > 0 };
  }

  /** Вхід на новому телефоні. 5 помилок з однієї адреси — ця адреса чекає годину. */
  async login(verifier: string | null, viaGoogle: boolean, tokenHash: string, deviceId: string, deviceName: string, ipKey = "") {
    if (!this.exists()) throw new HttpError(404, "no_user");
    const pairKey = "ip:" + ipKey;
    const pair = this.failRow(pairKey);
    if (pair.until > now()) throw new HttpError(429, "locked");
    const delay = this.accountDelay();
    if (delay) await new Promise((r) => setTimeout(r, delay));
    const stored = this.get("login_verifier");
    if (!stored) throw new HttpError(403, "no_password");
    if (!verifier || !timingSafeEqual(stored, verifier)) {
      this.countFail(pairKey, 5, HOUR);
      this.countFail("*", 0, 0);
      throw new HttpError(403, "wrong_password");
    }
    this.sql.exec("DELETE FROM login_fails WHERE k = ?", pairKey);
    const t = now();
    if (this.get("tfa") === "1") {
      if (viaGoogle) {
        // Пароль і Google разом — це вже два підтвердження.
        this.sql.exec("INSERT INTO devices (token_hash, device_id, name, role, created, last, trusted, trusted_at, alert_since, pending_since, ip, google, conf) VALUES (?, ?, ?, 'wait', ?, ?, 0, 0, 0, ?, ?, 1, '')",
          tokenHash, deviceId, deviceName, t, t, t, ipKey);
        this.confirmDevice(deviceId, "google");
        return { profile: await this.profile(this.get("id")), old_devices: [], restricted_until: 0, tfa: false };
      }
      // Двофакторний вхід: поки не підтверджено, новий телефон нічого не отримує; старі працюють далі.
      this.sql.exec("INSERT INTO devices (token_hash, device_id, name, role, created, last, trusted, trusted_at, alert_since, pending_since, ip, google, conf) VALUES (?, ?, ?, 'wait', ?, ?, 0, 0, 0, ?, ?, 0, '')",
        tokenHash, deviceId, deviceName, t, t, t, ipKey);
      this.alertTrusted(deviceId, deviceName, t, false);
      await this.pushWake("login");
      return { profile: null, old_devices: [], restricted_until: t + CONFIRM_WAIT, tfa: true };
    }
    // Старі робочі пристрої стають «лише для відповіді». 7 днів рахуються від цього моменту.
    const old = this.sql.exec("SELECT device_id FROM devices WHERE role = 'active'").toArray();
    this.sql.exec("UPDATE devices SET role = 'alert', alert_since = ? WHERE role = 'active'", t);
    this.sql.exec("DELETE FROM devices WHERE role = 'alert' AND alert_since > 0 AND alert_since < ?", t - ALERT_KEEP);
    // Новий пристрій працює одразу, але поки не підтверджений: довіреним не вважається.
    this.sql.exec(
      "INSERT INTO devices (token_hash, device_id, name, role, created, last, trusted, trusted_at, alert_since, pending_since, ip, google) VALUES (?, ?, ?, 'active', ?, ?, 0, 0, 0, ?, ?, ?)",
      tokenHash, deviceId, deviceName, t, t, t, ipKey, viaGoogle ? 1 : 0);
    // Сповіщення лише довіреним старим телефонам: «Хтось заходить у ваш акаунт. Це ви?»
    for (const ws of this.ctx.getWebSockets("trusted")) {
      try { ws.send(JSON.stringify({ t: "login_alert", device_id: deviceId, name: deviceName, ts: t, google: viaGoogle })); } catch { /* закритий */ }
    }
    await this.pushWake("login");
    return { profile: await this.profile(this.get("id")), old_devices: old.map((o) => o.device_id), restricted_until: t + CONFIRM_WAIT };
  }

  private trustedBefore(deviceId: string): { trusted_at: number } | null {
    const r = this.sql.exec("SELECT trusted, trusted_at, pending_since FROM devices WHERE device_id = ?", deviceId).toArray();
    if (!r.length || !r[0].trusted || (r[0].pending_since as number) > 0) return null;
    return { trusted_at: (r[0].trusted_at as number) || 0 };
  }

  private pendingFor(trustedAt: number, onlyActive: boolean, target?: string) {
    return this.sql.exec(
      `SELECT device_id, name, pending_since, google, ip, role, conf FROM devices WHERE pending_since > ? ${onlyActive ? "AND role IN ('active', 'wait')" : ""} ${target ? "AND device_id = ?" : ""} ORDER BY pending_since DESC`,
      ...(target ? [trustedAt, target] : [trustedAt])).toArray();
  }

  /** Невирішений вхід, про який має спитати цей (довірений) пристрій. Непідтвердженим не показується. */
  async pendingLogin(forDevice = ""): Promise<{ device_id: string; name: string; ts: number; google: boolean } | null> {
    if (!this.exists()) return null;
    const me = forDevice ? this.trustedBefore(forDevice) : { trusted_at: 0 };
    if (!me) return null;
    const p = this.pendingFor(me.trusted_at, true);
    if (!p.length) return null;
    return { device_id: p[0].device_id as string, name: p[0].name as string, ts: p[0].pending_since as number, google: !!p[0].google };
  }

  /** Відповідь зі старого телефона: так — це я, ні — заблокувати новий. Відповідати можуть лише довірені раніше пристрої. */
  async answerLogin(fromDevice: string, allow: boolean, target = "") {
    const me = this.trustedBefore(fromDevice);
    if (!me) throw new HttpError(403, "not_trusted");
    if (allow) {
      const p = this.pendingFor(me.trusted_at, true, target || undefined);
      if (!p.length) return { ok: true };
      for (const d of p) {
        if (d.role === "wait") this.confirmDevice(d.device_id as string, d.conf === "reset1" ? "reset" : "phone");
        else this.sql.exec("UPDATE devices SET trusted = 1, trusted_at = ?, pending_since = 0 WHERE device_id = ?", now(), d.device_id);
      }
      // Один робочий телефон: старі вимикаються, разом із непідтвердженими старшими входами.
      this.sql.exec("DELETE FROM devices WHERE role = 'alert' OR device_id = ?", fromDevice);
      this.closeSockets((tags) => tags.includes("alert") || tags.includes("d:" + fromDevice));
      return { ok: true };
    }
    const p = this.pendingFor(me.trusted_at, false, target || undefined);
    if (!p.length) return { ok: true };
    // Зб. 10: телефон, доданий менш ніж 7 днів тому, не може відхилити вхід власника через Google чи пошту.
    if (this.young(fromDevice) && p.some((d) => d.google || d.conf === "email" || d.conf === "reset1")) throw new HttpError(403, "too_new");
    const blocked: string[] = [];
    for (const d of p) {
      this.sql.exec("DELETE FROM devices WHERE device_id = ?", d.device_id);
      // Адреса, з якої зайшов чужий, не зможе входити добу. Інші адреси, зокрема власника, можуть.
      if (d.ip) this.sql.exec("INSERT OR REPLACE INTO login_fails (k, n, start, until) VALUES (?, 0, ?, ?)", "ip:" + d.ip, now(), now() + DAY);
      blocked.push(d.device_id as string);
    }
    this.closeSockets((tags) => blocked.some((b) => tags.includes("d:" + b)));
    this.sql.exec("UPDATE devices SET role = 'active', alert_since = 0 WHERE device_id = ?", fromDevice);
    return { ok: true, blocked: blocked[0], blocked_all: blocked };
  }

  // ---------- зб. 10, пункт 8: двофакторний вхід ----------

  private alertTrusted(deviceId: string, name: string, t: number, google: boolean) {
    for (const ws of this.ctx.getWebSockets("trusted")) {
      try { ws.send(JSON.stringify({ t: "login_alert", device_id: deviceId, name, ts: t, google })); } catch { /* закритий */ }
    }
  }

  /** Вхід підтверджено: новий телефон стає робочим, старі — «лише для відповіді» й перестають отримувати повідомлення. */
  private confirmDevice(deviceId: string, method: string) {
    const t = now();
    const others = this.sql.exec("SELECT device_id FROM devices WHERE role = 'active' AND device_id != ?", deviceId).toArray().map((r) => r.device_id as string);
    this.sql.exec("UPDATE devices SET role = 'alert', alert_since = ? WHERE role = 'active' AND device_id != ?", t, deviceId);
    this.sql.exec("DELETE FROM devices WHERE role = 'alert' AND alert_since > 0 AND alert_since < ?", t - ALERT_KEEP);
    this.sql.exec("UPDATE devices SET role = 'active', trusted = 1, trusted_at = ?, pending_since = 0, conf = ?, google = CASE WHEN ? = 'google' THEN 1 ELSE google END WHERE device_id = ?",
      t, method, method, deviceId);
    if (method === "reset") this.set("must_set_password", deviceId);
    this.closeSockets((tags) => others.some((o) => tags.includes("d:" + o)));
  }

  /** Пристрій доданий менш ніж 7 днів тому (перший телефон акаунта — ні). */
  young(deviceId: string): boolean {
    const r = this.sql.exec("SELECT created FROM devices WHERE device_id = ?", deviceId).toArray();
    if (!r.length) return true;
    const created = r[0].created as number;
    const account = Number(this.get("created") ?? 0);
    return created > now() - 7 * DAY && created - account > HOUR;
  }

  async tfaState(deviceId: string) {
    return {
      on: this.get("tfa") === "1",
      has_password: this.get("login_verifier") !== null,
      google: this.get("google_sub") !== null,
      email: this.get("email_hmac") !== null,
      young: this.young(deviceId),
      must_set_password: this.get("must_set_password") === deviceId,
    };
  }

  checkVerifier(verifier: unknown): boolean {
    const stored = this.get("login_verifier");
    return !!stored && typeof verifier === "string" && timingSafeEqual(stored, verifier);
  }

  async setTfa(on: boolean) { this.set("tfa", on ? "1" : null); }
  async setEmailHmac(h: string | null) { this.set("email_hmac", h); }
  async emailMatches(h: string) { const s = this.get("email_hmac"); return !!s && timingSafeEqual(s, h); }
  async googleSub() { return this.get("google_sub"); }
  async passwordSet(deviceId: string) { if (this.get("must_set_password") === deviceId) this.set("must_set_password", null); }

  /**
   * Код із 6 цифр: діє 10 хвилин, 5 спроб. Не більше 5 листів на годину для акаунта.
   * purpose: set (нова пошта), login (вхід на новому телефоні), second (друге підтвердження), reset (забув пароль).
   * Повертає код, якщо лист треба надіслати; null — ліміт листів.
   */
  /** Лише для перевірок на комп'ютері (TEST_HOOKS): останній код, бо справжній лист не йде. */
  async testCode() { return this.env.TEST_HOOKS === "1" ? this.get("test_code") : null; }

  async codeStart(purpose: string, hmac: string, deviceId: string): Promise<string | null> {
    if (!this.exists()) return null;
    if (!this.hit({ key: "email_send", n: 5, windowMs: HOUR })) return null;
    const code = String(100000 + (crypto.getRandomValues(new Uint32Array(1))[0] % 900000));
    const salt = [...crypto.getRandomValues(new Uint8Array(12))].map((b) => b.toString(16).padStart(2, "0")).join("");
    const h = [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(salt + code)))].map((b) => b.toString(16).padStart(2, "0")).join("");
    this.set("email_code", JSON.stringify({ purpose, hmac, device: deviceId, salt, h, exp: now() + 10 * 60_000, tries: 0 }));
    if (this.env.TEST_HOOKS === "1") this.set("test_code", code); // лише для перевірок на комп'ютері
    return code;
  }

  /** Перевіряє код. Повертає відбиток пошти, до якої він ішов, або null. */
  async codeCheck(purpose: string, code: string, deviceId: string): Promise<string | null> {
    const raw = this.get("email_code");
    if (!raw) return null;
    const c = JSON.parse(raw) as { purpose: string; hmac: string; device: string; salt: string; h: string; exp: number; tries: number };
    if (c.purpose !== purpose || c.device !== deviceId || c.exp < now() || c.tries >= 5) { if (c.exp < now() || c.tries >= 5) this.set("email_code", null); return null; }
    const h = [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(c.salt + String(code).trim())))].map((b) => b.toString(16).padStart(2, "0")).join("");
    if (!timingSafeEqual(h, c.h)) { c.tries++; this.set("email_code", c.tries >= 5 ? null : JSON.stringify(c)); return null; }
    this.set("email_code", null);
    return c.hmac;
  }

  /** Вхід на новому телефоні підтверджено через Google чи пошту. Для «Забув пароль» — лише перший крок. */
  async factorDone(deviceId: string, method: "google" | "email") {
    const r = this.sql.exec("SELECT role, conf FROM devices WHERE device_id = ?", deviceId).toArray();
    if (!r.length || r[0].role !== "wait") return { ok: true, confirmed: true };
    if (r[0].conf === "reset0") {
      // Забув пароль: тепер старі телефони мають 24 години, щоб підтвердити або відхилити.
      const t = now();
      this.sql.exec("UPDATE devices SET conf = 'reset1', pending_since = ?, google = ? WHERE device_id = ?", t, method === "google" ? 1 : 0, deviceId);
      const name = this.sql.exec("SELECT name FROM devices WHERE device_id = ?", deviceId).one().name as string;
      this.alertTrusted(deviceId, name, t, method === "google");
      await this.pushWake("login");
      return { ok: true, confirmed: false, restricted_until: t + CONFIRM_WAIT };
    }
    this.confirmDevice(deviceId, method);
    return { ok: true, confirmed: true };
  }

  /** «Забув пароль»: новий телефон без пароля. Потрібні Google чи пошта, а потім «Так, це я» або 24 години. */
  async resetStart(tokenHash: string, deviceId: string, deviceName: string, ipKey: string) {
    if (!this.exists()) throw new HttpError(404, "no_user");
    if (this.get("google_sub") === null && this.get("email_hmac") === null) throw new HttpError(403, "no_second_factor");
    const t = now();
    this.sql.exec("INSERT INTO devices (token_hash, device_id, name, role, created, last, trusted, trusted_at, alert_since, pending_since, ip, google, conf) VALUES (?, ?, ?, 'wait', ?, ?, 0, 0, 0, 0, ?, 0, 'reset0')",
      tokenHash, deviceId, deviceName, t, t, ipKey);
    // Незавершені спроби старші за добу прибираємо.
    this.sql.exec("DELETE FROM devices WHERE role = 'wait' AND conf = 'reset0' AND created < ?", t - DAY);
    return { ok: true };
  }

  async waitInfo(deviceId: string) {
    const r = this.sql.exec("SELECT role, conf, pending_since FROM devices WHERE device_id = ?", deviceId).toArray();
    if (!r.length) return { role: "gone" };
    return { role: r[0].role, conf: r[0].conf, restricted_until: (r[0].pending_since as number) ? (r[0].pending_since as number) + CONFIRM_WAIT : 0,
      google: this.get("google_sub") !== null, email: this.get("email_hmac") !== null };
  }

  /** «Вийти на цьому пристрої» або «Вийти на всіх інших». */
  async logout(deviceId: string, allOthers: boolean) {
    if (allOthers) {
      const others = this.sql.exec("SELECT device_id FROM devices WHERE device_id != ?", deviceId).toArray().map((r) => r.device_id as string);
      this.sql.exec("DELETE FROM devices WHERE device_id != ?", deviceId);
      this.closeSockets((tags) => others.some((o) => tags.includes("d:" + o)));
      return { ok: true, removed: others.length };
    }
    this.sql.exec("DELETE FROM devices WHERE device_id = ?", deviceId);
    this.closeSockets((tags) => tags.includes("d:" + deviceId));
    return { ok: true, removed: 1 };
  }

  /** Довірений телефон дозволяє вхід: знімає всі блокування й сповільнення. */
  async unlockLogin() {
    this.sql.exec("DELETE FROM login_fails");
    return { ok: true };
  }

  private closeSockets(match: (tags: string[]) => boolean) {
    for (const ws of this.ctx.getWebSockets()) {
      if (match(this.ctx.getTags(ws))) try { ws.close(4001, "device_removed"); } catch { /* уже закритий */ }
    }
  }

  async devices() {
    if (this.fresh) return [];
    return this.sql.exec("SELECT device_id, name, role, created, last, trusted, pending_since, conf FROM devices ORDER BY created").toArray();
  }

  async loginLocked() {
    if (this.fresh) return false;
    return this.sql.exec("SELECT COUNT(*) AS n FROM login_fails WHERE until > ? OR (k = '*' AND n > 10 AND start > ?)", now(), now() - HOUR).one().n as number > 0;
  }

  async removeDevice(deviceId: string) {
    this.sql.exec("DELETE FROM devices WHERE device_id = ? AND role != 'active'", deviceId);
    this.closeSockets((tags) => tags.includes("d:" + deviceId));
  }

  /** Лише для автоматичних перевірок (TEST_HOOKS): зсунути час пристроїв у минуле. */
  async testShift(ms: number, account = false) {
    if (account) this.set("created", String(Number(this.get("created") ?? now()) - ms));
    this.sql.exec("UPDATE devices SET created = created - ?, alert_since = CASE WHEN alert_since > 0 THEN alert_since - ? ELSE 0 END, pending_since = CASE WHEN pending_since > 0 THEN pending_since - ? ELSE 0 END, trusted_at = CASE WHEN trusted_at > 0 THEN trusted_at - ? ELSE 0 END", ms, ms, ms, ms);
    return { ok: true };
  }

  // ---------- ключі ----------

  async uploadKeys(otks: Record<string, { key: string; sig: string }>, fallback: Record<string, { key: string; sig: string }>, replace = false) {
    this.ensure();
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
    if (this.fresh) return { count: 0 };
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
    if (this.fresh) return null;
    const r = this.sql.exec("SELECT state FROM contacts WHERE user = ?", user).toArray();
    return r.length ? (r[0].state as string) : null;
  }

  async contact(user: string) {
    return this.contactState(user);
  }

  async setContact(user: string, state: string | null, name = "") {
    this.ensure();
    if (state === null) this.sql.exec("DELETE FROM contacts WHERE user = ?", user);
    else this.sql.exec(
      "INSERT INTO contacts (user, state, name, ts) VALUES (?, ?, ?, ?) ON CONFLICT(user) DO UPDATE SET state = excluded.state, name = CASE WHEN excluded.name != '' THEN excluded.name ELSE contacts.name END, ts = excluded.ts",
      user, state, name, now());
  }

  async contacts() {
    if (this.fresh) return [];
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

  /**
   * 5.2 (зб. 10): чи вміє програма цього користувача забирати дописи каналу з сервера.
   * Нова програма шле caps ["posts"]; стара — нічого. Якщо за 30 днів заходила стара програма,
   * їй і далі надсилається повний допис, щоб вона нічого не пропустила.
   */
  async noteCaps(caps: string[]) {
    if (this.fresh) return;
    if (caps.includes("posts")) { if (this.get("cap_posts") === null) this.set("cap_posts", String(now())); }
    else if (Number(this.get("old_client") ?? 0) < now() - 3600_000) this.set("old_client", String(now()));
  }

  /** Короткий знак «новий допис» замість повного. false — треба надіслати повний (стара програма). */
  async deliverPost(m: Incoming): Promise<boolean> {
    if (!this.exists()) return true;
    if (this.get("cap_posts") === null || Number(this.get("old_client") ?? 0) > now() - 30 * 24 * 3600_000) return false;
    await this.deliver({ ...m, type: 11, body: JSON.stringify({ post: m.id }) });
    return true;
  }

  async inbox(limit = 100) {
    this.fetched++;
    if (this.fresh) return [];
    const rows = this.sql.exec("SELECT seq, id, sender, type, body, grp, ts FROM messages ORDER BY seq LIMIT ?", Math.min(limit, 200)).toArray();
    return rows.map((r) => ({
      seq: r.seq, id: (r.id as string).slice((r.sender as string).length + 1), sender: r.sender, type: r.type, body: r.body,
      group: r.grp ?? undefined, ts: r.ts,
    }));
  }

  /** Телефон підтвердив: повідомлення збережене в нього, тут його можна стерти. */
  async ack(seqs: number[]) {
    if (this.fresh) return { left: 0 };
    for (const s of seqs.slice(0, 500)) this.sql.exec("DELETE FROM messages WHERE seq = ?", s);
    return { left: this.sql.exec("SELECT COUNT(*) AS n FROM messages").one().n };
  }

  private async wake() {
    const sockets = this.ctx.getWebSockets("active");
    for (const ws of sockets) {
      try { ws.send('{"t":"new"}'); } catch { /* закритий */ }
    }
    if (!sockets.length) await this.pushWake("new");
    else if (!this.pushTimer) this.ctx.waitUntil(this.pushIfSilent(this.fetched));
    await this.ensureAlarm();
  }

  /** Скільки разів телефон забирав повідомлення (для pushIfSilent). */
  private fetched = 0;
  private pushTimer = false;

  /**
   * З'єднання відкрите, але телефон міг «заморозити» програму з вимкненим екраном (OnePlus): сигнал у з'єднання
   * тоді губиться, і дзвінок починався лише після відкриття програми. Якщо за 2 секунди ніхто не забрав нове —
   * будимо телефон через Google. Двох однакових сповіщень не буде: сигнал порожній, повідомлення має свій номер.
   */
  private async pushIfSilent(before: number) {
    this.pushTimer = true;
    try { await new Promise((r) => setTimeout(r, 2000)); } finally { this.pushTimer = false; }
    if (this.fetched === before) await this.pushWake("new");
  }

  private async pushWake(kind: string) {
    const token = this.get("push_token");
    if (token && this.env.FCM_SERVICE_ACCOUNT) {
      try {
        // Зб. 11: адреса більше не діє — забуваємо її, щоб не слати даремно. Програма покладе нову сама.
        const code = await sendPush(this.env, token, kind);
        this.set("push_last", `${now()}:${code}`);
        if (code === 404) this.set("push_token", null);
      } catch { this.set("push_last", `${now()}:0`); /* сповіщення не обов'язкове */ }
    }
  }

  private async ensureAlarm() {
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(now() + DAY);
  }

  async alarm() {
    if (this.fresh) return;
    // Прибирання: старі повідомлення (30 днів) і записи для захисту від повторів.
    this.sql.exec("DELETE FROM messages WHERE ts < ?", now() - MESSAGE_TTL);
    this.sql.exec("DELETE FROM seen WHERE ts < ?", now() - MESSAGE_TTL);
    if (this.exists()) await this.ctx.storage.setAlarm(now() + DAY);
  }

  // ---------- зв'язок у реальному часі ----------

  async fetch(request: Request): Promise<Response> {
    const role = request.headers.get("x-lastivka-role") ?? "active";
    const device = (request.headers.get("x-lastivka-device") ?? "").slice(0, 40);
    const trusted = request.headers.get("x-lastivka-trusted") === "1";
    if (request.headers.get("upgrade") !== "websocket") return new Response("expected websocket", { status: 426 });
    this.ensure();
    const pair = new WebSocketPair();
    this.ctx.acceptWebSocket(pair[1], [role, "d:" + device, trusted ? "trusted" : "untrusted"]);
    if (role === "alert" && trusted) {
      const p = await this.pendingLogin(device);
      if (p) pair[1].send(JSON.stringify({ t: "login_alert", ...p }));
    }
    const count = this.sql.exec("SELECT COUNT(*) AS n FROM messages").one().n as number;
    if (count > 0) pair[1].send('{"t":"new"}');
    return new Response(null, { status: 101, webSocket: pair[0] });
  }

  async webSocketMessage(ws: WebSocket, msg: string | ArrayBuffer) {
    if (msg === "ping") { ws.send("pong"); return; }
    // Зб. 10, пункт 13В: знак «друкує». Іде лише через відкрите з'єднання, зашифрований, на сервері не зберігається.
    if (typeof msg !== "string" || msg.length > 4096 || !msg.startsWith("{")) return;
    let o: { t?: string; to?: string; group?: string; type?: number; body?: string };
    try { o = JSON.parse(msg); } catch { return; }
    if (o.t !== "typing" || !this.ctx.getTags(ws).includes("active")) return;
    const att = (ws.deserializeAttachment() as { ty?: number } | null) ?? {};
    if (now() - (att.ty ?? 0) < 1000) return; // не частіше ніж раз на секунду з одного з'єднання (програма сама — раз на 4 с)
    att.ty = now(); ws.serializeAttachment(att);
    const me = this.get("id"); if (!me) return;
    const body = String(o.body ?? "").slice(0, 2048); const type = Number(o.type) || 0;
    const ns = <T extends Rpc.DurableObjectBranded | undefined>(n: DurableObjectNamespace<T & Rpc.DurableObjectBranded>) =>
      this.env.JURISDICTION ? n.jurisdiction(this.env.JURISDICTION as DurableObjectJurisdiction) : n;
    const box = (u: string) => ns(this.env.MAILBOX).get(ns(this.env.MAILBOX).idFromName(u));
    try {
      if (typeof o.group === "string" && o.group) {
        const g = ns(this.env.GROUP).get(ns(this.env.GROUP).idFromName(o.group));
        if (!(await g.isMember(me))) return;
        const ids = (await g.memberIds()).filter((u) => u !== me).slice(0, 200);
        await Promise.all(ids.map((u) => box(u).typing(me, o.group!, type, body)));
      } else if (typeof o.to === "string" && this.contactState(o.to) === "friend") {
        await box(o.to).typing(me, "", type, body);
      }
    } catch { /* знак необов'язковий */ }
  }

  /** Передати знак «друкує» на відкриті з'єднання. Нічого не записується. */
  async typing(from: string, group: string, type: number, body: string) {
    if (!this.exists()) return;
    if (!group && this.contactState(from) !== "friend") return;
    const s = JSON.stringify({ t: "typing", from, group, type, body });
    for (const ws of this.ctx.getWebSockets("active")) { try { ws.send(s); } catch { /* закритий */ } }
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
    this.fresh = true; // нічого не лишилося, навіть порожніх таблиць
    return { friends };
  }
}
