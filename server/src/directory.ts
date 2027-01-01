// Довідник: хто є в «Ластівці». Імена для входу, запрошення, скарги,
// обмеження на створення акаунтів. Один об'єкт на весь сервер.

import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env";
import { DAY, HttpError, handleBase, now, randomId } from "./util";

export interface Ticket { sub: string; email?: string; access_token?: string; refresh_token?: string | null; expires_in?: number }

export class Directory extends DurableObject<Env> {
  sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS users (id TEXT PRIMARY KEY, name TEXT, handle TEXT UNIQUE, searchable INTEGER DEFAULT 0, google_sub TEXT UNIQUE, created INTEGER);
      CREATE TABLE IF NOT EXISTS invites (hash TEXT PRIMARY KEY, inviter TEXT, kind TEXT DEFAULT 'friend', target TEXT, created INTEGER, expires INTEGER, used_by TEXT, uses INTEGER DEFAULT 0, max_uses INTEGER DEFAULT 1);
      CREATE TABLE IF NOT EXISTS reports (id INTEGER PRIMARY KEY AUTOINCREMENT, reporter TEXT, target TEXT, reason TEXT, ts INTEGER);
      CREATE TABLE IF NOT EXISTS limits (k TEXT PRIMARY KEY, n INTEGER, start INTEGER);
      CREATE TABLE IF NOT EXISTS challenges (c TEXT PRIMARY KEY, ts INTEGER);
      CREATE TABLE IF NOT EXISTS tickets (t TEXT PRIMARY KEY, data TEXT, ts INTEGER);
      -- Зб. 10, пункт 10: один Google — до трьох своїх акаунтів (раніше п'яти, наявні лишаються). Старі прив'язки (users.google_sub) лишаються.
      CREATE TABLE IF NOT EXISTS google_links (sub TEXT, user TEXT, ts INTEGER, PRIMARY KEY (sub, user));
      -- Зб. 11, пункт 3: приблизний трафік через посередника за місяць (з повідомлень телефонів після дзвінків).
      CREATE TABLE IF NOT EXISTS turn_usage (month TEXT, provider TEXT, bytes INTEGER DEFAULT 0, level INTEGER DEFAULT 0, PRIMARY KEY (month, provider));
      CREATE TABLE IF NOT EXISTS kv (k TEXT PRIMARY KEY, v TEXT);
    `);
  }

  /** Обмеження частоти: не більше limit подій за windowMs для ключа. */
  async hit(key: string, limit: number, windowMs: number): Promise<boolean> {
    const t = now();
    const r = this.sql.exec("SELECT n, start FROM limits WHERE k = ?", key).toArray();
    if (!r.length || (r[0].start as number) + windowMs < t) {
      this.sql.exec("INSERT OR REPLACE INTO limits (k, n, start) VALUES (?, 1, ?)", key, t);
      return true;
    }
    if ((r[0].n as number) >= limit) return false;
    this.sql.exec("UPDATE limits SET n = n + 1 WHERE k = ?", key);
    return true;
  }

  async challenge(): Promise<string> {
    const c = randomId(24);
    this.sql.exec("INSERT INTO challenges (c, ts) VALUES (?, ?)", c, now());
    this.sql.exec("DELETE FROM challenges WHERE ts < ?", now() - 3600 * 1000);
    return c;
  }

  async useChallenge(c: string): Promise<boolean> {
    const r = this.sql.exec("SELECT ts FROM challenges WHERE c = ?", c).toArray();
    if (!r.length) return false;
    this.sql.exec("DELETE FROM challenges WHERE c = ?", c);
    return (r[0].ts as number) > now() - 3600 * 1000;
  }

  /** Новий користувач: id і вільне ім'я для входу (volodymyr4821). */
  async addUser(name: string): Promise<{ id: string; handle: string }> {
    const id = randomId(16);
    const base = handleBase(name);
    let handle = "";
    for (let i = 0; i < 50; i++) {
      const n = 1000 + Math.floor(Math.random() * 9000);
      const h = `${base}${n}`;
      if (!this.sql.exec("SELECT 1 FROM users WHERE handle = ?", h).toArray().length) { handle = h; break; }
    }
    if (!handle) handle = `${base}${randomId(6)}`;
    this.sql.exec("INSERT INTO users (id, name, handle, created) VALUES (?, ?, ?, ?)", id, name, handle, now());
    return { id, handle };
  }

  async update(id: string, p: { name?: string; handle?: string; searchable?: boolean; google_sub?: string }) {
    if (p.handle !== undefined) {
      const taken = this.sql.exec("SELECT id FROM users WHERE handle = ?", p.handle).toArray();
      if (taken.length && taken[0].id !== id) throw new HttpError(409, "handle_taken");
      this.sql.exec("UPDATE users SET handle = ? WHERE id = ?", p.handle, id);
    }
    if (p.google_sub !== undefined) {
      const all = await this.byGoogleAll(p.google_sub);
      if (!all.includes(id)) {
        if (all.length >= 3) throw new HttpError(409, "google_full");
        this.sql.exec("INSERT OR IGNORE INTO google_links (sub, user, ts) VALUES (?, ?, ?)", p.google_sub, id, now());
      }
    }
    if (p.name !== undefined) this.sql.exec("UPDATE users SET name = ? WHERE id = ?", p.name, id);
    if (p.searchable !== undefined) this.sql.exec("UPDATE users SET searchable = ? WHERE id = ?", p.searchable ? 1 : 0, id);
  }

  async turnUsage(month: string): Promise<Record<string, number>> {
    const out: Record<string, number> = {};
    for (const row of this.sql.exec("SELECT provider, bytes FROM turn_usage WHERE month = ?", month).toArray()) out[row.provider as string] = row.bytes as number;
    return out;
  }

  /** Додає трафік. Повертає рівень, якого щойно досягли: 1 — попередити власника, 2 — перейти на запасну службу, 0 — нічого нового. */
  async addTurnUsage(month: string, provider: string, bytes: number, warnAt: number, stopAt: number): Promise<{ bytes: number; crossed: number }> {
    this.sql.exec("INSERT OR IGNORE INTO turn_usage (month, provider, bytes, level) VALUES (?, ?, 0, 0)", month, provider);
    this.sql.exec("UPDATE turn_usage SET bytes = bytes + ? WHERE month = ? AND provider = ?", Math.max(0, Math.floor(bytes)), month, provider);
    const row = this.sql.exec("SELECT bytes, level FROM turn_usage WHERE month = ? AND provider = ?", month, provider).toArray()[0];
    const b = row.bytes as number; const lvl = row.level as number;
    const want = b >= stopAt ? 2 : b >= warnAt ? 1 : 0;
    if (want > lvl) { this.sql.exec("UPDATE turn_usage SET level = ? WHERE month = ? AND provider = ?", want, month, provider); return { bytes: b, crossed: want }; }
    return { bytes: b, crossed: 0 };
  }

  async turnReset(month: string): Promise<void> { this.sql.exec("DELETE FROM turn_usage WHERE month = ?", month); }

  async kvGet(k: string): Promise<string | null> { const r = this.sql.exec("SELECT v FROM kv WHERE k = ?", k).toArray(); return r.length ? (r[0].v as string) : null; }
  async kvSet(k: string, v: string | null): Promise<void> { if (v === null) this.sql.exec("DELETE FROM kv WHERE k = ?", k); else this.sql.exec("INSERT OR REPLACE INTO kv (k, v) VALUES (?, ?)", k, v); }

  async byHandle(handle: string): Promise<string | null> {
    const r = this.sql.exec("SELECT id FROM users WHERE handle = ?", handle).toArray();
    return r.length ? (r[0].id as string) : null;
  }

  async byGoogle(sub: string): Promise<string | null> {
    return (await this.byGoogleAll(sub))[0] ?? null;
  }

  /** Усі свої акаунти з цим Google (до п'яти), від найстарішого. */
  async byGoogleAll(sub: string): Promise<string[]> {
    const out: string[] = [];
    for (const r of this.sql.exec("SELECT id FROM users WHERE google_sub = ?", sub).toArray()) out.push(r.id as string);
    for (const r of this.sql.exec("SELECT user FROM google_links WHERE sub = ? ORDER BY ts", sub).toArray()) if (!out.includes(r.user as string)) out.push(r.user as string);
    // Видалені акаунти не показуємо.
    return out.filter((u) => this.sql.exec("SELECT 1 FROM users WHERE id = ?", u).toArray().length > 0).slice(0, 5);
  }

  /** Пошук лише серед тих, хто дозволив себе знаходити. */
  async search(q: string) {
    const h = q.toLowerCase().replace(/^@/, "");
    if (h.length < 3) return [];
    return this.sql
      .exec("SELECT id, name, handle FROM users WHERE searchable = 1 AND (handle = ? OR handle LIKE ?) LIMIT 20", h, `${h.replace(/[%_]/g, "")}%`)
      .toArray();
  }

  // ---------- запрошення ----------

  async addInvite(hash: string, inviter: string, kind: string, target: string | null, days: number, maxUses: number) {
    const count = this.sql.exec("SELECT COUNT(*) AS n FROM invites WHERE inviter = ? AND expires > ?", inviter, now()).one().n as number;
    if (count > 200) throw new HttpError(429, "too_many_invites");
    this.sql.exec("INSERT OR REPLACE INTO invites (hash, inviter, kind, target, created, expires, max_uses) VALUES (?, ?, ?, ?, ?, ?, ?)",
      hash, inviter, kind, target, now(), now() + days * DAY, maxUses);
    this.sql.exec("DELETE FROM invites WHERE expires < ?", now() - DAY);
  }

  async invite(hash: string) {
    const r = this.sql.exec("SELECT inviter, kind, target, expires, uses, max_uses FROM invites WHERE hash = ?", hash).toArray();
    if (!r.length) return null;
    const i = r[0];
    const valid = (i.expires as number) > now() && (i.uses as number) < (i.max_uses as number);
    return { inviter: i.inviter as string, kind: i.kind as string, target: i.target as string | null, valid };
  }

  async useInvite(hash: string, by: string) {
    const i = await this.invite(hash);
    if (!i || !i.valid) throw new HttpError(410, "invite_expired");
    if (i.inviter === by && i.kind === "friend") throw new HttpError(400, "own_invite");
    this.sql.exec("UPDATE invites SET uses = uses + 1, used_by = ? WHERE hash = ?", by, hash);
    return i;
  }

  async inviteUses(hash: string) {
    const r = this.sql.exec("SELECT expires, uses, max_uses FROM invites WHERE hash = ?", hash).toArray();
    if (!r.length) return null;
    return { uses: r[0].uses as number, valid: (r[0].expires as number) > now() && (r[0].uses as number) < (r[0].max_uses as number) };
  }

  /** Скасувати посилання групи (його міг створити інший адміністратор). Права перевіряє група. */
  async removeInviteAny(hash: string) {
    this.sql.exec("DELETE FROM invites WHERE hash = ? AND kind = 'group'", hash);
  }

  async removeInvite(hash: string, by: string) {
    this.sql.exec("DELETE FROM invites WHERE hash = ? AND inviter = ?", hash, by);
  }

  // ---------- скарги та видалення ----------

  async report(reporter: string, target: string, reason: string) {
    this.sql.exec("INSERT INTO reports (reporter, target, reason, ts) VALUES (?, ?, ?, ?)", reporter, target, reason.slice(0, 500), now());
  }

  async reports() {
    return this.sql.exec("SELECT * FROM reports ORDER BY id DESC LIMIT 200").toArray();
  }

  async removeUser(id: string) {
    this.sql.exec("DELETE FROM users WHERE id = ?", id);
    this.sql.exec("DELETE FROM invites WHERE inviter = ?", id);
    this.sql.exec("DELETE FROM reports WHERE reporter = ?", id);
    this.sql.exec("DELETE FROM google_links WHERE user = ?", id);
  }

  // ---------- одноразові квитки після входу через Google ----------

  async putTicket(data: Ticket): Promise<string> {
    const t = randomId(32);
    this.sql.exec("DELETE FROM tickets WHERE ts < ?", now() - 10 * 60 * 1000);
    this.sql.exec("INSERT INTO tickets (t, data, ts) VALUES (?, ?, ?)", t, JSON.stringify(data), now());
    return t;
  }

  async takeTicket(t: string): Promise<Ticket | null> {
    const r = this.sql.exec("SELECT data, ts FROM tickets WHERE t = ?", t).toArray();
    if (!r.length) return null;
    this.sql.exec("DELETE FROM tickets WHERE t = ?", t);
    if ((r[0].ts as number) < now() - 10 * 60 * 1000) return null;
    return JSON.parse(r[0].data as string) as Ticket;
  }

  async stats() {
    return { users: this.sql.exec("SELECT COUNT(*) AS n FROM users").one().n };
  }
}
