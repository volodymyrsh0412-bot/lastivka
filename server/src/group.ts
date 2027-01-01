// Група: хто в ній і хто адміністратор. Текст повідомлень сервер не бачить,
// він лише розсилає зашифроване повідомлення кожному учасникові.

import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env";
import { HttpError, now } from "./util";

export type Role = "owner" | "admin" | "member";
const MAX_MEMBERS = 200;
const MAX_CHANNEL = 1000;

export class Group extends DurableObject<Env> {
  sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
      CREATE TABLE IF NOT EXISTS members (user TEXT PRIMARY KEY, role TEXT, name TEXT, joined INTEGER);
      -- 0.3: нові таблиці лише додаються; старі групи працюють як раніше.
      CREATE TABLE IF NOT EXISTS bans (user TEXT PRIMARY KEY, by TEXT, ts INTEGER);
      CREATE TABLE IF NOT EXISTS requests (user TEXT PRIMARY KEY, name TEXT, ts INTEGER);
      CREATE TABLE IF NOT EXISTS sent (user TEXT PRIMARY KEY, last INTEGER, win INTEGER, n INTEGER);
      CREATE TABLE IF NOT EXISTS log (ts INTEGER, by TEXT, action TEXT, target TEXT);
      CREATE TABLE IF NOT EXISTS views (post TEXT, user TEXT, PRIMARY KEY (post, user));
      -- 5.2 (зб. 10): допис каналу зберігається тут один раз, зашифрований; телефони самі його забирають.
      CREATE TABLE IF NOT EXISTS posts (seq INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT UNIQUE, sender TEXT, ts INTEGER, body TEXT);
    `);
  }

  private get(k: string) {
    const r = this.sql.exec("SELECT v FROM meta WHERE k = ?", k).toArray();
    return r.length ? (r[0].v as string) : null;
  }

  private set(k: string, v: string | null) {
    if (v === null) this.sql.exec("DELETE FROM meta WHERE k = ?", k);
    else this.sql.exec("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", k, v);
  }

  private role(user: string): Role | null {
    const r = this.sql.exec("SELECT role FROM members WHERE user = ?", user).toArray();
    return r.length ? (r[0].role as Role) : null;
  }

  private requireAdmin(user: string) {
    const r = this.role(user);
    if (r !== "owner" && r !== "admin") throw new HttpError(403, "not_admin");
  }

  /**
   * 6.2 (зб. 10): окремі права кожного адміністратора. Зберігаються в meta як rights_<user>.
   * Чого немає — дозволено, тож адміністратори старих груп мають усі права, як і раніше.
   * info — назва, опис і налаштування; members — додавати, вилучати, блокувати, заявки, обмеження учасників;
   * links — посилання-запрошення; admins — призначати адміністраторів; delete — видаляти чужі повідомлення; pin — закріплювати.
   */
  private rights(user: string): Record<string, boolean> {
    try { return JSON.parse(this.get("rights_" + user) ?? "{}"); } catch { return {}; }
  }

  private requireRight(user: string, right: string) {
    const r = this.role(user);
    if (r === "owner") return;
    if (r !== "admin") throw new HttpError(403, "not_admin");
    if (this.rights(user)[right] === false) throw new HttpError(403, "no_right");
  }

  private forget(user: string) { this.set("rights_" + user, null); this.set("mperm_" + user, null); }

  private mapOf(prefix: string): Record<string, unknown> {
    const out: Record<string, unknown> = {};
    for (const row of this.sql.exec("SELECT k, v FROM meta WHERE k LIKE ?", prefix + "%").toArray()) {
      try { out[(row.k as string).slice(prefix.length)] = JSON.parse(row.v as string); } catch { /* пропустити зіпсоване */ }
    }
    return out;
  }

  /** Лише власник міняє права адміністратора. */
  async setRights(by: string, user: string, rights: string) {
    if (this.role(by) !== "owner") throw new HttpError(403, "not_owner");
    if (this.role(user) !== "admin") throw new HttpError(400, "not_admin_target");
    this.set("rights_" + user, rights === "{}" ? null : rights);
    this.log(by, "rights", user);
    return this.info();
  }

  /** Обмеження окремого учасника (ключі m_*): false — не можна, незалежно від загальних дозволів групи. */
  async setMemberPerms(by: string, user: string, perms: string) {
    this.requireRight(by, "members");
    if (this.role(user) !== "member") throw new HttpError(400, "not_member_target");
    this.set("mperm_" + user, perms === "{}" ? null : perms);
    this.log(by, "member_perms", user);
    return this.info();
  }

  async create(id: string, owner: string, ownerName: string, name: string) {
    if (this.get("id")) throw new HttpError(409, "exists");
    this.set("id", id);
    this.set("name", name);
    this.set("created", String(now()));
    this.sql.exec("INSERT INTO members VALUES (?, 'owner', ?, ?)", owner, ownerName, now());
    return this.info();
  }

  private log(by: string, action: string, target = "") {
    this.sql.exec("INSERT INTO log VALUES (?, ?, ?, ?)", now(), by, action, target);
    this.sql.exec("DELETE FROM log WHERE ts < ?", now() - 90 * 24 * 3600 * 1000); // журнал — 90 днів
  }

  async info() {
    if (!this.get("id")) return null;
    return {
      id: this.get("id"),
      name: this.get("name"),
      about: this.get("about") ?? "",
      only_admins_write: this.get("only_admins_write") === "1",
      slow: Number(this.get("slow") ?? 0),
      approve: this.get("approve") === "1",
      members_add: this.get("members_add") === "1",
      members_pin: this.get("members_pin") === "1",
      channel: this.get("channel") === "1",
      comments: this.get("comments") !== "0",
      /** Дозволи як текст JSON (програма розбирає сама). */
      perms: this.get("perms") ?? "{}",
      /** 6.2: права адміністраторів і обмеження учасників, як текст JSON {користувач: {...}}. */
      rights: JSON.stringify(this.mapOf("rights_")),
      mperms: JSON.stringify(this.mapOf("mperm_")),
      requests: this.sql.exec("SELECT COUNT(*) AS n FROM requests").one().n as number,
      members: this.sql.exec("SELECT user, role, name, joined FROM members ORDER BY joined").toArray(),
    };
  }

  async isMember(user: string) {
    return this.role(user) !== null;
  }

  async canWrite(user: string) {
    const r = this.role(user);
    if (!r) return false;
    if (this.get("only_admins_write") === "1") return r === "owner" || r === "admin";
    return true;
  }

  /**
   * Повільний режим і захист від спаму (Є). Адміністраторів не обмежує.
   * Новачок (менше 10 хвилин у групі) — не більше 5 повідомлень за хвилину, решта — 30.
   */
  async checkSend(user: string) {
    const r = this.role(user);
    if (r === "owner" || r === "admin") return;
    const t = now();
    const row = this.sql.exec("SELECT last, win, n FROM sent WHERE user = ?", user).toArray()[0];
    const slow = Number(this.get("slow") ?? 0);
    if (slow > 0 && row && t - (row.last as number) < slow * 1000) {
      throw new HttpError(429, "slow_mode", String(Math.ceil((slow * 1000 - (t - (row.last as number))) / 1000)));
    }
    const joined = (this.sql.exec("SELECT joined FROM members WHERE user = ?", user).toArray()[0]?.joined as number) ?? 0;
    const limit = t - joined < 10 * 60 * 1000 ? 5 : 30;
    let win = (row?.win as number) ?? t, n = (row?.n as number) ?? 0;
    if (t - win > 60 * 1000) { win = t; n = 0; }
    if (n >= limit) throw new HttpError(429, "too_fast");
    this.sql.exec("INSERT OR REPLACE INTO sent VALUES (?, ?, ?, ?)", user, t, win, n + 1);
  }

  /** Канал (Е): пише лише адміністратор; учасники — лише коментарі, якщо їх увімкнено. */
  async canSend(user: string, comment: boolean) {
    const r = this.role(user);
    if (!r) return false;
    if (r === "owner" || r === "admin") return true;
    if (this.get("channel") === "1") return comment && this.get("comments") !== "0";
    return this.get("only_admins_write") !== "1";
  }

  async setChannel(on: boolean) { this.set("channel", on ? "1" : "0"); }

  async canAdd(user: string) {
    const r = this.role(user);
    return r === "owner" || (r === "admin" && this.rights(user).members !== false) || (r === "member" && this.get("members_add") === "1");
  }

  async isBanned(user: string) {
    // Тимчасова заборона (6.5): минув строк — заборона знімається сама.
    const until = Number(this.get("ban_until_" + user) ?? 0);
    if (until > 0 && until < now()) { this.sql.exec("DELETE FROM bans WHERE user = ?", user); this.set("ban_until_" + user, null); return false; }
    return this.sql.exec("SELECT 1 FROM bans WHERE user = ?", user).toArray().length > 0;
  }

  /** Вхід за посиланням: якщо ввімкнено схвалення — заявка, інакше одразу учасник. */
  async join(user: string, name: string): Promise<"joined" | "requested" | "banned"> {
    if (await this.isBanned(user)) return "banned";
    if (this.role(user)) return "joined";
    if (this.get("approve") === "1") {
      this.sql.exec("INSERT OR REPLACE INTO requests VALUES (?, ?, ?)", user, name, now());
      return "requested";
    }
    await this.add(null, [{ id: user, name }]);
    return "joined";
  }

  async requestList(by: string) {
    this.requireRight(by, "members");
    return this.sql.exec("SELECT user, name, ts FROM requests ORDER BY ts").toArray();
  }

  async answerRequest(by: string, user: string, ok: boolean) {
    this.requireRight(by, "members");
    const r = this.sql.exec("SELECT name FROM requests WHERE user = ?", user).toArray();
    if (!r.length) return false;
    this.sql.exec("DELETE FROM requests WHERE user = ?", user);
    if (ok) { await this.add(null, [{ id: user, name: r[0].name as string }]); this.log(by, "approved", user); }
    else this.log(by, "declined", user);
    return ok;
  }

  async ban(by: string, user: string, on: boolean, hours = 0) {
    this.requireRight(by, "members");
    this.set("ban_until_" + user, on && hours > 0 ? String(now() + hours * 3600_000) : null);
    if (on) {
      if (this.role(user) === "owner") throw new HttpError(403, "owner");
      if (this.role(user) === "admin" && this.role(by) !== "owner") throw new HttpError(403, "not_owner");
      this.sql.exec("INSERT OR REPLACE INTO bans VALUES (?, ?, ?)", user, by, now());
      this.sql.exec("DELETE FROM members WHERE user = ?", user);
      this.sql.exec("DELETE FROM requests WHERE user = ?", user);
      this.forget(user);
      this.log(by, "banned", user);
    } else { this.sql.exec("DELETE FROM bans WHERE user = ?", user); this.log(by, "unbanned", user); }
    return this.info();
  }

  async banList(by: string) {
    this.requireRight(by, "members");
    const list = this.sql.exec("SELECT user, by, ts FROM bans ORDER BY ts DESC").toArray();
    return list.map((b) => ({ ...b, until: Number(this.get("ban_until_" + String(b.user)) ?? 0) }));
  }

  /** Кілька посилань-запрошень (6.3): назва, строк, скільки разів. Самі коди лише в того, хто створив. */
  async addLink(by: string, hash: string, name: string, expires: number, max: number) {
    this.requireRight(by, "links");
    const list = JSON.parse(this.get("links") ?? "[]") as { hash: string; name: string; expires: number; max: number; by: string }[];
    if (list.length >= 30) throw new HttpError(429, "too_many_links");
    list.push({ hash, name: name.slice(0, 40), expires, max, by });
    this.set("links", JSON.stringify(list));
    this.log(by, "link_added", name.slice(0, 40));
  }

  async links(by: string) {
    this.requireRight(by, "links");
    const list = JSON.parse(this.get("links") ?? "[]") as { hash: string; name: string; expires: number; max: number; by: string }[];
    return list.filter((l) => l.expires > now() - 7 * 24 * 3600_000);
  }

  async removeLink(by: string, hash: string) {
    this.requireRight(by, "links");
    const list = JSON.parse(this.get("links") ?? "[]") as { hash: string }[];
    this.set("links", JSON.stringify(list.filter((l) => l.hash !== hash)));
    this.log(by, "link_removed", "");
  }

  /** Перегляди дописів каналу (5.1): кожен учасник рахується один раз. Сервер знає лише номер допису. */
  async seen(user: string, posts: string[]) {
    if (!this.role(user)) return;
    for (const p of posts.slice(0, 100)) if (/^[A-Za-z0-9_-]{4,64}$/.test(p)) this.sql.exec("INSERT OR IGNORE INTO views VALUES (?, ?)", p, user);
  }

  async viewCounts(user: string, posts: string[]) {
    if (!this.role(user)) return {};
    const out: Record<string, number> = {};
    for (const p of posts.slice(0, 200)) out[p] = this.sql.exec("SELECT COUNT(*) AS n FROM views WHERE post = ?", p).one().n as number;
    return out;
  }

  /** 5.2: зберегти допис каналу один раз. Тримаємо останні 10 000 дописів. */
  async storePost(id: string, sender: string, body: string) {
    this.sql.exec("INSERT OR IGNORE INTO posts (id, sender, ts, body) VALUES (?, ?, ?, ?)", id, sender, now(), body);
    const n = this.sql.exec("SELECT COUNT(*) AS n FROM posts").one().n as number;
    if (n > 10000) this.sql.exec("DELETE FROM posts WHERE seq IN (SELECT seq FROM posts ORDER BY seq LIMIT ?)", n - 10000);
  }

  /** 5.2, 5.3: дописи після номера after (для нового підписника — з початку). Лише учасникам. */
  async posts(user: string, after: number, limit: number) {
    if (!this.role(user)) throw new HttpError(403, "not_member");
    return this.sql.exec("SELECT seq, id, sender, ts, body FROM posts WHERE seq > ? ORDER BY seq LIMIT ?", after, Math.max(1, Math.min(200, limit))).toArray();
  }

  async isChannel() { return this.get("channel") === "1"; }

  async adminLog(by: string) {
    this.requireAdmin(by);
    return this.sql.exec("SELECT ts, by, action, target FROM log ORDER BY ts DESC LIMIT 200").toArray();
  }

  async memberIds(): Promise<string[]> {
    return this.sql.exec("SELECT user FROM members").toArray().map((r) => r.user as string);
  }

  async add(by: string | null, users: { id: string; name: string }[]) {
    if (by !== null && !(await this.canAdd(by))) throw new HttpError(403, "not_admin");
    const count = this.sql.exec("SELECT COUNT(*) AS n FROM members").one().n as number;
    // 5.2 (зб. 10): допис каналу лежить на сервері один раз, тож у каналі може бути більше людей (розрахунок у docs/navantazhennia.md).
    if (count + users.length > (this.get("channel") === "1" ? MAX_CHANNEL : MAX_MEMBERS)) throw new HttpError(409, "group_full");
    for (const u of users) {
      // Адміністратор, який сам додає, знімає заборону. Звичайний учасник заблокованого не додасть.
      if (await this.isBanned(u.id)) { if (by !== null && this.role(by) !== "member") this.sql.exec("DELETE FROM bans WHERE user = ?", u.id); else continue; }
      this.sql.exec("INSERT OR IGNORE INTO members VALUES (?, 'member', ?, ?)", u.id, u.name, now());
      if (by !== null) this.log(by, "added", u.id);
    }
    return this.info();
  }

  async remove(by: string, user: string) {
    const target = this.role(user);
    if (!target) return this.info();
    if (by !== user) {
      this.requireRight(by, "members");
      if (target === "owner") throw new HttpError(403, "owner");
      if (target === "admin" && this.role(by) !== "owner") throw new HttpError(403, "not_owner");
    }
    this.sql.exec("DELETE FROM members WHERE user = ?", user);
    this.forget(user);
    if (by !== user) this.log(by, "removed", user);
    if (target === "owner") {
      // Власник вийшов: власником стає найстаріший адміністратор або учасник.
      const next = this.sql.exec("SELECT user FROM members ORDER BY CASE role WHEN 'admin' THEN 0 ELSE 1 END, joined LIMIT 1").toArray();
      if (next.length) this.sql.exec("UPDATE members SET role = 'owner' WHERE user = ?", next[0].user);
    }
    return this.info();
  }

  async setRole(by: string, user: string, role: Role) {
    if (role === "owner") throw new HttpError(400, "bad_role");
    const byRole = this.role(by);
    if (byRole !== "owner" && !(byRole === "admin" && role === "admin" && this.rights(by).admins !== false)) throw new HttpError(403, "not_owner");
    if (this.role(user) === "owner") throw new HttpError(403, "owner");
    this.sql.exec("UPDATE members SET role = ? WHERE user = ?", role, user);
    this.forget(user);
    this.log(by, role === "admin" ? "made_admin" : "removed_admin", user);
    return this.info();
  }

  async update(by: string, p: { name?: string; about?: string; only_admins_write?: boolean; slow?: number; approve?: boolean; members_add?: boolean; members_pin?: boolean; comments?: boolean; perms?: string }) {
    this.requireRight(by, "info");
    if (p.name) this.set("name", p.name);
    if (p.about !== undefined) this.set("about", p.about.slice(0, 300));
    if (p.only_admins_write !== undefined) this.set("only_admins_write", p.only_admins_write ? "1" : "0");
    if (p.slow !== undefined) this.set("slow", String(Math.max(0, Math.min(3600, Math.floor(p.slow)))));
    if (p.approve !== undefined) this.set("approve", p.approve ? "1" : "0");
    if (p.members_add !== undefined) this.set("members_add", p.members_add ? "1" : "0");
    if (p.members_pin !== undefined) this.set("members_pin", p.members_pin ? "1" : "0");
    if (p.comments !== undefined) this.set("comments", p.comments ? "1" : "0");
    if (p.perms !== undefined) {
      // Нові дозволи дописуються до старих (ключ, якого немає в запиті, лишається як був).
      const merged = { ...(JSON.parse(this.get("perms") ?? "{}") as object), ...(JSON.parse(p.perms) as object) };
      this.set("perms", JSON.stringify(merged));
    }
    this.log(by, "updated", Object.keys(p).join(","));
    return this.info();
  }

  async setInvite(by: string, hash: string | null) {
    this.requireRight(by, "links");
    const old = this.get("invite");
    this.set("invite", hash);
    return { old };
  }

  async invite() {
    return this.get("invite");
  }

  async wipe() {
    await this.ctx.storage.deleteAll();
  }
}
