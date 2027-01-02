// Група: хто в ній і хто адміністратор. Текст повідомлень сервер не бачить,
// він лише розсилає зашифроване повідомлення кожному учасникові.

import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env";
import { HttpError, now, randomId } from "./util";

export type Role = "owner" | "admin" | "member";
const MAX_MEMBERS = 200;
const MAX_CHANNEL = 1000;

// ---------- Завдання 12: кімнати «Вітальні»; 14: коридори ----------
// Обмеження — тут, в одному місці. Програма бере їх із сервера (hallInfo.limits), а не тримає власні числа.
/** Скільки людей можна прийняти в коридор разом з адміністратором (14: Вова попросив шість). */
export const MAX_ROOM_PEOPLE = 6;
/** Скільки кімнат у коридорі. */
export const MAX_HALL_ROOMS = 10;
/** Скільки людей одночасно в одній кімнаті: вибирає той, хто керує кімнатою; від початку — найбільше. */
export const ROOM_CAPS = [2, 3, 4, 5, 6];
export const ROOM_CAP_DEFAULT = 6;
/** Пароль кімнати: після п'яти невдалих спроб — пауза 5 хвилин (окремо для кожної людини й кімнати). */
const ROOM_PW_TRIES = 5;
const ROOM_PW_PAUSE = 5 * 60_000;
/** Що бачить стара програма (12, 13), коли її кімната з паролем: назва коридору й прохання оновитися. */
const LEGACY_UPDATE = "%1$s — оновіть Ластівку";
/** Телефон пише «я тут» раз на хвилину; хто мовчить довше — зник (сів акумулятор, зник інтернет). */
export const ROOM_HERE_TTL = 170_000;
const ROOM_HERE_WRITE = 110_000;
const ROOM_BOARD_MAX = 20;
const ROOM_CALL_EVERY = 5 * 60_000;
export type RoomMember = { user: string; nick: string; role: string; here: boolean; name?: string; handle?: string | null };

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
      -- 12: кімнати. Лише нові таблиці; старі групи їх не використовують.
      CREATE TABLE IF NOT EXISTS nicks (user TEXT PRIMARY KEY, nick TEXT);
      CREATE TABLE IF NOT EXISTS here (user TEXT PRIMARY KEY, ts INTEGER);
      CREATE TABLE IF NOT EXISTS board (id TEXT PRIMARY KEY, ts INTEGER, text TEXT);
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

  /** 12: посилання кімнати — лише в адміністратора. */
  async roomSetInvite(by: string, hash: string | null) { this.requireOwner(by); this.set("invite", hash); }


  // ---------------------------------------------------------------- 12: кімнати; 14: коридор із кімнатами
  //
  // 14: цей об'єкт (вид «room») — КОРИДОР. Спільне на коридор: назва, адміністратор, прийняті люди, псевдоніми, видалені,
  // запити, дошка, посилання. Кімнати — таблиця rooms. Перша кімната коридору має той самий id, що й коридор:
  // так кімнати збірок 12 і 13 стали коридорами з однією кімнатою, а старі програми працюють із нею.
  // Нові кімнати мають id = id коридору + "0" + 8 знаків (у самих id цифри 0 немає).

  /** У пам'яті: коли телефон востаннє сказав «я тут». У базу пишемо рідше, щоб берегти безкоштовний тариф. */
  private seenAt = new Map<string, number>();
  private roomsReady = false;

  async isRoom() { return this.get("kind") === "room"; }

  /** 14: перенесення старої кімнати в коридор — лише додаємо, нічого старого не стираємо. */
  private ensureRooms() {
    if (this.roomsReady || this.get("kind") !== "room") return;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS rooms (id TEXT PRIMARY KEY, name TEXT, ord INTEGER, cap INTEGER, creator TEXT, salt TEXT, pw TEXT, gen INTEGER, keygen INTEGER, playing TEXT, created INTEGER);
      CREATE TABLE IF NOT EXISTS unlocked (room TEXT, user TEXT, gen INTEGER, PRIMARY KEY (room, user));
      CREATE TABLE IF NOT EXISTS tries (room TEXT, user TEXT, n INTEGER, until INTEGER, PRIMARY KEY (room, user));
      CREATE TABLE IF NOT EXISTS guests (room TEXT, user TEXT, PRIMARY KEY (room, user));
      CREATE TABLE IF NOT EXISTS makers (user TEXT PRIMARY KEY);
      CREATE TABLE IF NOT EXISTS whereat (user TEXT PRIMARY KEY, room TEXT);
    `);
    if (this.get("rooms_v") === null && this.get("id")) {
      const id = this.get("id")!;
      if (!this.sql.exec("SELECT 1 FROM rooms LIMIT 1").toArray().length) {
        this.sql.exec("INSERT INTO rooms VALUES (?, ?, 0, ?, ?, NULL, NULL, 0, 0, ?, ?)", id, this.get("name"), ROOM_CAP_DEFAULT, this.owner(), this.get("playing"), now());
        // Хто був усередині старої кімнати — тепер у її першій кімнаті.
        for (const r of this.sql.exec("SELECT user FROM here").toArray()) this.sql.exec("INSERT OR IGNORE INTO whereat VALUES (?, ?)", r.user, id);
      }
      this.set("rooms_v", "1");
    }
    this.roomsReady = true;
  }

  async roomCreate(id: string, owner: string, ownerName: string, nick: string, name: string, firstRoom?: string) {
    if (this.get("id")) throw new HttpError(409, "exists");
    this.set("id", id); this.set("name", name); this.set("kind", "room"); this.set("approve", "1");
    this.set("created", String(now()));
    this.sql.exec("INSERT INTO members VALUES (?, 'owner', ?, ?)", owner, ownerName, now());
    this.sql.exec("INSERT OR REPLACE INTO nicks VALUES (?, ?)", owner, nick);
    this.ensureRooms();
    if (firstRoom !== undefined) this.sql.exec("UPDATE rooms SET name = ? WHERE id = ?", firstRoom, id);
  }

  private owner(): string | null {
    const r = this.sql.exec("SELECT user FROM members WHERE role = 'owner'").toArray();
    return r.length ? (r[0].user as string) : null;
  }

  private requireOwner(user: string) { if (this.owner() !== user) throw new HttpError(403, "not_admin"); }

  private nick(user: string): string {
    const r = this.sql.exec("SELECT nick FROM nicks WHERE user = ?", user).toArray();
    return r.length ? (r[0].nick as string) : "";
  }

  private nickTaken(nick: string, except: string): boolean {
    const low = nick.trim().toLocaleLowerCase();
    return this.sql.exec("SELECT user, nick FROM nicks").toArray().some((r) => r.user !== except && (r.nick as string).trim().toLocaleLowerCase() === low &&
      (this.role(r.user as string) !== null || this.sql.exec("SELECT 1 FROM requests WHERE user = ?", r.user).toArray().length > 0));
  }

  // ---------- кімнати коридору

  private roomRow(id: string): Record<string, SqlStorageValue> | null {
    this.ensureRooms();
    return this.sql.exec("SELECT * FROM rooms WHERE id = ?", id).toArray()[0] ?? null;
  }

  private roomIds(): string[] { this.ensureRooms(); return this.sql.exec("SELECT id FROM rooms ORDER BY ord, created").toArray().map((r) => r.id as string); }

  /** Кімната для старих програм (12, 13): та, що має id коридору, а якщо її видалили — перша за порядком. */
  private legacyId(): string | null {
    const id = this.get("id");
    if (id && this.roomRow(id)) return id;
    return this.roomIds()[0] ?? null;
  }

  private isMaker(user: string) { return this.sql.exec("SELECT 1 FROM makers WHERE user = ?", user).toArray().length > 0; }

  /** Хто керує кімнатою: адміністратор коридору або той, хто її створив, поки має дозвіл і прийнятий. */
  private manages(room: Record<string, SqlStorageValue>, user: string): boolean {
    if (this.owner() === user) return true;
    return room.creator === user && this.role(user) !== null && this.isMaker(user);
  }

  private requireManage(room: string, user: string) {
    const r = this.roomRow(room);
    if (!r) throw new HttpError(404, "no_room");
    if (!this.manages(r, user)) throw new HttpError(403, "not_admin");
    return r;
  }

  /** Чи людина може бути в кімнаті, отримувати її сигнали, ключі чату й повідомлення. */
  private hasAccess(room: Record<string, SqlStorageValue>, user: string): boolean {
    if (this.role(user) === null) return false;
    if (!room.pw) return true;
    if (this.owner() === user || room.creator === user) return true;
    if (this.sql.exec("SELECT 1 FROM guests WHERE room = ? AND user = ?", room.id, user).toArray().length) return true;
    return this.sql.exec("SELECT 1 FROM unlocked WHERE room = ? AND user = ? AND gen = ?", room.id, user, room.gen).toArray().length > 0;
  }

  /** Кому розсилати повідомлення чату кімнати (зашифровані Megolm) і ключі до нього. */
  async roomChatIds(room: string): Promise<string[] | null> {
    const r = this.roomRow(room);
    if (!r) return null;
    return (await this.memberIds()).filter((u) => this.hasAccess(r, u));
  }

  async roomCanChat(room: string, user: string) { const r = this.roomRow(room); return !!r && this.hasAccess(r, user); }

  /** Хто зараз у коридорі будь-де (лише прийняті), і в якій кімнаті. */
  private whereMap(): Map<string, string> {
    this.ensureRooms();
    const t = now();
    const alive = new Set<string>();
    for (const [u, ts] of this.seenAt) if (t - ts < ROOM_HERE_TTL) alive.add(u);
    for (const r of this.sql.exec("SELECT user, ts FROM here").toArray()) if (t - (r.ts as number) < ROOM_HERE_TTL && !this.seenAt.has(r.user as string)) alive.add(r.user as string);
    const out = new Map<string, string>();
    for (const r of this.sql.exec("SELECT user, room FROM whereat").toArray()) {
      const u = r.user as string;
      if (alive.has(u) && this.role(u) !== null && r.room) out.set(u, r.room as string);
    }
    return out;
  }

  private presentIn(room: string): string[] { return [...this.whereMap()].filter(([, r]) => r === room).map(([u]) => u); }

  /** Для старих програм: хто в «їхній» кімнаті. */
  private presentIds(): string[] { const l = this.legacyId(); return l ? this.presentIn(l) : []; }

  private peopleCount() { return this.sql.exec("SELECT COUNT(*) AS n FROM members").one().n as number; }

  private playingOf(r: Record<string, SqlStorageValue>) { try { return JSON.parse((r.playing as string) ?? "null"); } catch { return null; } }

  /** 14: повний опис коридору для людини. Адміністратор бачить ще й справжні імена (names дає сервер із профілів). */
  async hallInfo(viewer: string, names?: Record<string, { name: string; handle: string | null }>) {
    if (!this.get("id")) return null;
    const role = this.role(viewer);
    if (!role) throw new HttpError(403, "not_member");
    const admin = role === "owner";
    const where = this.whereMap();
    const members = this.sql.exec("SELECT user, role FROM members ORDER BY joined").toArray().map((r) => {
      const u = r.user as string;
      const m: Record<string, unknown> = { user: u, nick: this.nick(u), role: r.role, room: where.get(u) ?? null, here: where.has(u), maker: this.isMaker(u) };
      if (admin && names?.[u]) { m.name = names[u].name; m.handle = names[u].handle; }
      return m;
    });
    const rooms = this.sql.exec("SELECT * FROM rooms ORDER BY ord, created").toArray().map((r) => {
      const access = this.hasAccess(r, viewer);
      const o: Record<string, unknown> = {
        id: r.id, name: r.name, cap: r.cap, creator: r.creator, locked: !!r.pw, playing: this.playingOf(r),
        here: [...where].filter(([, x]) => x === r.id).map(([u]) => u), access, manage: this.manages(r, viewer), keygen: r.keygen,
      };
      if (access) o.access_list = members.map((m) => m.user as string).filter((u) => this.hasAccess(r, u));
      return o;
    });
    const out: Record<string, unknown> = {
      id: this.get("id"), name: this.get("name"), owner: this.owner(), admin, nick: this.nick(viewer), maker: admin || this.isMaker(viewer),
      members, rooms, board: this.sql.exec("SELECT id, ts, text FROM board ORDER BY ts DESC").toArray(),
      limits: { rooms: MAX_HALL_ROOMS, people: MAX_ROOM_PEOPLE, caps: ROOM_CAPS, pw_min: 4 },
    };
    if (admin) {
      out.requests = this.sql.exec("SELECT user, name, ts FROM requests ORDER BY ts").toArray().map((r) => ({ user: r.user, nick: this.nick(r.user as string), name: names?.[r.user as string]?.name ?? r.name, handle: names?.[r.user as string]?.handle ?? null, ts: r.ts }));
      out.removed = this.sql.exec("SELECT user, ts FROM bans ORDER BY ts DESC").toArray().map((r) => ({ user: r.user, nick: this.nick(r.user as string), name: names?.[r.user as string]?.name ?? "", handle: names?.[r.user as string]?.handle ?? null, ts: r.ts }));
    }
    return out;
  }

  /** Кого адміністраторові треба показати з обома іменами: учасники, заявки, видалені. */
  async roomPeopleIds(): Promise<string[]> {
    const ids = new Set<string>();
    for (const t of ["members", "requests", "bans"]) for (const r of this.sql.exec(`SELECT user FROM ${t}`).toArray()) ids.add(r.user as string);
    return [...ids];
  }

  /** Новий пароль: телефон надсилає не пароль, а його відбиток (PBKDF2 на телефоні); тут — ще сіль і SHA-256. */
  private async pwHash(salt: string, derived: string) {
    const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode("lastivka-room-pw:" + salt + ":" + derived));
    return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
  }

  private static okDerived(v: unknown): v is string { return typeof v === "string" && /^[A-Za-z0-9_-]{40,90}$/.test(v); }

  /** suffix — 8 знаків, які вибрав телефон (щоб одразу порахувати відбиток пароля з id кімнати). */
  async roomAdd(by: string, name: string, cap: number, derived: string | null, suffix?: string): Promise<string> {
    this.ensureRooms();
    if (this.role(by) === null) throw new HttpError(403, "not_member");
    if (this.owner() !== by && !this.isMaker(by)) throw new HttpError(403, "not_admin");
    if (this.roomIds().length >= MAX_HALL_ROOMS) throw new HttpError(409, "rooms_full");
    if (!ROOM_CAPS.includes(cap)) cap = ROOM_CAP_DEFAULT;
    let id = this.get("id")! + "0" + (typeof suffix === "string" && /^[a-z2-9]{8}$/.test(suffix) ? suffix : randomId(8));
    if (this.sql.exec("SELECT 1 FROM rooms WHERE id = ?", id).toArray().length) id = this.get("id")! + "0" + randomId(8);
    let salt: string | null = null, pw: string | null = null;
    if (derived !== null) { if (!Group.okDerived(derived)) throw new HttpError(400, "bad_password"); salt = randomId(16); pw = await this.pwHash(salt, derived); }
    const ord = (this.sql.exec("SELECT COALESCE(MAX(ord), -1) AS m FROM rooms").one().m as number) + 1;
    this.sql.exec("INSERT INTO rooms VALUES (?, ?, ?, ?, ?, ?, ?, 0, 0, NULL, ?)", id, name, ord, cap, by, salt, pw, now());
    this.log(by, "room_add", id);
    return id;
  }

  /** Назва, кількість людей, пароль (derived — новий, null — прибрати, undefined — не міняти). */
  async roomEdit(by: string, room: string, name: string | null, cap: number | null, derived: string | null | undefined) {
    const r = this.requireManage(room, by);
    if (name) this.sql.exec("UPDATE rooms SET name = ? WHERE id = ?", name, room);
    if (cap !== null) { if (!ROOM_CAPS.includes(cap)) throw new HttpError(400, "bad_cap"); this.sql.exec("UPDATE rooms SET cap = ? WHERE id = ?", cap, room); }
    if (derived !== undefined) {
      let salt: string | null = null, pw: string | null = null;
      if (derived !== null) { if (!Group.okDerived(derived)) throw new HttpError(400, "bad_password"); salt = randomId(16); pw = await this.pwHash(salt, derived); }
      const gen = (r.gen as number) + 1;
      this.sql.exec("UPDATE rooms SET salt = ?, pw = ?, gen = ?, keygen = keygen + 1 WHERE id = ?", salt, pw, gen, room);
      this.sql.exec("DELETE FROM unlocked WHERE room = ?", room);
      this.sql.exec("DELETE FROM tries WHERE room = ?", room);
      // Хто вже в кімнаті, той лишається (до виходу); наступного разу потрібен новий пароль.
      if (pw) for (const u of this.presentIn(room)) this.sql.exec("INSERT OR REPLACE INTO guests VALUES (?, ?)", room, u);
      this.log(by, derived === null ? "room_pw_off" : "room_pw", room);
    }
  }

  async roomOrder(by: string, room: string, dir: number) {
    this.requireOwner(by);
    const ids = this.roomIds();
    const i = ids.indexOf(room);
    const j = i + (dir < 0 ? -1 : 1);
    if (i < 0 || j < 0 || j >= ids.length) return;
    [ids[i], ids[j]] = [ids[j], ids[i]];
    ids.forEach((id, n) => this.sql.exec("UPDATE rooms SET ord = ? WHERE id = ?", n, id));
  }

  /** Видалити кімнату. Повертає, хто в ній був (вони тепер у коридорі). */
  async roomDelete(by: string, room: string): Promise<{ name: string; inside: string[] }> {
    const r = this.requireManage(room, by);
    const inside = this.presentIn(room);
    for (const t of ["unlocked", "tries", "guests"]) this.sql.exec(`DELETE FROM ${t} WHERE room = ?`, room);
    this.sql.exec("DELETE FROM whereat WHERE room = ?", room);
    this.sql.exec("DELETE FROM rooms WHERE id = ?", room);
    this.log(by, "room_delete", room);
    return { name: r.name as string, inside };
  }

  async roomName(room: string) { return (this.roomRow(room)?.name as string) ?? ""; }

  /**
   * Зайти в кімнату (з коридору чи з іншої кімнати). Одночасно людина лише в одній кімнаті.
   * derived — відбиток пароля з телефона. Перевіряє сервер: місця, пароль, пауза після п'яти невдалих спроб.
   */
  async roomEnter(user: string, room: string, derived: string | null): Promise<{ result: string; wait?: number; prev?: string | null; where?: Record<string, string> }> {
    const r = this.roomRow(room);
    if (!r) throw new HttpError(404, "no_room");
    if (this.role(user) === null) throw new HttpError(403, "not_member");
    const where = this.whereMap();
    const prev = where.get(user) ?? null;
    if (prev !== room) {
      if (this.presentIn(room).length >= (r.cap as number)) return { result: "full" };
      if (!this.hasAccess(r, user)) {
        const t = this.sql.exec("SELECT n, until FROM tries WHERE room = ? AND user = ?", room, user).toArray()[0];
        if (t && (t.until as number) > now()) return { result: "wait", wait: Math.ceil(((t.until as number) - now()) / 1000) };
        if (derived === null) return { result: "need_password" };
        if (!Group.okDerived(derived) || (await this.pwHash(r.salt as string, derived)) !== r.pw) {
          const n = ((t?.n as number) ?? 0) + 1;
          if (n >= ROOM_PW_TRIES) this.sql.exec("INSERT OR REPLACE INTO tries VALUES (?, ?, 0, ?)", room, user, now() + ROOM_PW_PAUSE);
          else this.sql.exec("INSERT OR REPLACE INTO tries VALUES (?, ?, ?, 0)", room, user, n);
          return { result: n >= ROOM_PW_TRIES ? "wait" : "bad_password", wait: n >= ROOM_PW_TRIES ? ROOM_PW_PAUSE / 1000 : undefined };
        }
        this.sql.exec("DELETE FROM tries WHERE room = ? AND user = ?", room, user);
        this.sql.exec("INSERT OR REPLACE INTO unlocked VALUES (?, ?, ?)", room, user, r.gen);
      }
      if (prev) this.leftRoom(user, prev);
    }
    this.sql.exec("INSERT OR REPLACE INTO whereat VALUES (?, ?)", user, room);
    this.touch(user, true);
    if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(now() + 60_000);
    return { result: "ok", prev, where: Object.fromEntries(this.whereMap()) };
  }

  /** Людина вийшла з кімнати: одноразовий дозвіл після переведення згорає, музика з її телефона замовкає. */
  private leftRoom(user: string, room: string) {
    this.sql.exec("DELETE FROM guests WHERE room = ? AND user = ?", room, user);
    const r = this.roomRow(room);
    const p = r ? this.playingOf(r) : null;
    if (r && p && p.type === "music" && (p.by ?? this.owner()) === user) this.sql.exec("UPDATE rooms SET playing = NULL WHERE id = ?", room);
  }

  private touch(user: string, write: boolean) {
    const t = now();
    this.seenAt.set(user, t);
    const row = this.sql.exec("SELECT ts FROM here WHERE user = ?", user).toArray()[0];
    if (write || !row || t - (row.ts as number) > ROOM_HERE_WRITE) this.sql.exec("INSERT OR REPLACE INTO here VALUES (?, ?)", user, t);
  }

  /** Вийти в коридор. Повертає, з якої кімнати. */
  async roomExit(user: string): Promise<string | null> {
    const prev = this.whereMap().get(user) ?? null;
    this.seenAt.delete(user);
    this.sql.exec("DELETE FROM here WHERE user = ?", user);
    this.sql.exec("DELETE FROM whereat WHERE user = ?", user);
    if (prev) this.leftRoom(user, prev);
    return prev;
  }

  /** «Я тут» раз на хвилину, поки людина в кімнаті. */
  async roomPing(user: string): Promise<{ room: string | null; where: Record<string, string> }> {
    if (this.role(user) === null) throw new HttpError(403, "not_member");
    const row = this.sql.exec("SELECT room FROM whereat WHERE user = ?", user).toArray()[0];
    if (row?.room && this.roomRow(row.room as string)) {
      this.touch(user, false);
      if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(now() + 60_000);
    }
    return { room: this.whereMap().get(user) ?? null, where: Object.fromEntries(this.whereMap()) };
  }

  /** «Перевести в іншу кімнату»: лише адміністратор; пароль не потрібен, але лише на цей один раз. */
  async roomMove(by: string, user: string, room: string): Promise<"ok" | "full" | "none"> {
    this.requireOwner(by);
    const r = this.roomRow(room);
    if (!r || this.role(user) === null) return "none";
    if (this.whereMap().get(user) !== room && this.presentIn(room).length >= (r.cap as number)) return "full";
    if (!this.hasAccess(r, user)) this.sql.exec("INSERT OR REPLACE INTO guests VALUES (?, ?)", room, user);
    this.log(by, "moved", user);
    return "ok";
  }

  /** «Вивести в коридор»: той, хто керує кімнатою. Адміністратора вивести не можна. */
  async roomKickOut(by: string, room: string, user: string) {
    this.requireManage(room, by);
    if (user === this.owner()) throw new HttpError(400, "owner");
    if (this.whereMap().get(user) !== room) return false;
    await this.roomExit(user);
    return true;
  }

  async roomSetMaker(by: string, user: string, on: boolean) {
    this.requireOwner(by);
    if (this.role(user) === null || user === by) throw new HttpError(400, "bad_user");
    if (on) this.sql.exec("INSERT OR IGNORE INTO makers VALUES (?)", user); else this.sql.exec("DELETE FROM makers WHERE user = ?", user);
  }

  /** Коротко для старих програм (12, 13): одна кімната коридору. З паролем — прохання оновити. */
  async roomSummary(viewer: string) {
    if (!this.get("id") || !this.role(viewer)) return null;
    const l = this.legacyId();
    const r = l ? this.roomRow(l) : null;
    const locked = !r || (!!r.pw && !this.hasAccess(r, viewer));
    return {
      id: this.get("id"), name: locked ? LEGACY_UPDATE.replace("%1$s", this.get("name") ?? "") : (r!.name as string), owner: this.owner(),
      here: this.presentIds().length, playing: r && !locked ? this.playingOf(r) : null, nick: this.nick(viewer), board: this.sql.exec("SELECT COUNT(*) AS n FROM board").one().n,
    };
  }

  /** Опис для старих програм: як раніше, але кімната — перша кімната коридору. */
  async roomInfo(viewer: string, names?: Record<string, { name: string; handle: string | null }>) {
    if (!this.get("id")) return null;
    const role = this.role(viewer);
    if (!role) throw new HttpError(403, "not_member");
    const admin = role === "owner";
    const s = (await this.roomSummary(viewer))!;
    const present = new Set(this.presentIds());
    const members: RoomMember[] = this.sql.exec("SELECT user, role FROM members ORDER BY joined").toArray().map((r) => {
      const u = r.user as string;
      const m: RoomMember = { user: u, nick: this.nick(u), role: r.role as string, here: present.has(u) };
      if (admin && names?.[u]) { m.name = names[u].name; m.handle = names[u].handle; }
      return m;
    });
    const out: Record<string, unknown> = {
      id: this.get("id"), name: s.name, owner: this.owner(), admin, nick: this.nick(viewer), max: MAX_ROOM_PEOPLE,
      members, playing: s.playing, board: this.sql.exec("SELECT id, ts, text FROM board ORDER BY ts DESC").toArray(),
    };
    if (admin) {
      out.requests = this.sql.exec("SELECT user, name, ts FROM requests ORDER BY ts").toArray().map((r) => ({ user: r.user, nick: this.nick(r.user as string), name: names?.[r.user as string]?.name ?? r.name, handle: names?.[r.user as string]?.handle ?? null, ts: r.ts }));
      out.removed = this.sql.exec("SELECT user, ts FROM bans ORDER BY ts DESC").toArray().map((r) => ({ user: r.user, nick: this.nick(r.user as string), name: names?.[r.user as string]?.name ?? "", handle: names?.[r.user as string]?.handle ?? null, ts: r.ts }));
    }
    return out;
  }

  /** Запит за посиланням. Дозвіл потрібен один раз на весь коридор; хто вже прийнятий, заходить одразу. */
  async roomJoin(user: string, name: string, nick: string): Promise<"member" | "requested" | "banned" | "full" | "nick_taken"> {
    if (this.role(user)) return "member";
    if (this.sql.exec("SELECT 1 FROM bans WHERE user = ?", user).toArray().length) return "banned";
    if (this.peopleCount() >= MAX_ROOM_PEOPLE) return "full";
    if (this.nickTaken(nick, user)) return "nick_taken";
    this.sql.exec("INSERT OR REPLACE INTO requests VALUES (?, ?, ?)", user, name, now());
    this.sql.exec("INSERT OR REPLACE INTO nicks VALUES (?, ?)", user, nick);
    return "requested";
  }

  async roomAnswer(by: string, user: string, ok: boolean): Promise<"added" | "declined" | "full" | "none"> {
    this.requireOwner(by);
    const r = this.sql.exec("SELECT name FROM requests WHERE user = ?", user).toArray();
    if (!r.length) return "none";
    if (ok && this.peopleCount() >= MAX_ROOM_PEOPLE) return "full";
    this.sql.exec("DELETE FROM requests WHERE user = ?", user);
    if (!ok) { this.sql.exec("DELETE FROM nicks WHERE user = ?", user); this.log(by, "declined", user); return "declined"; }
    this.sql.exec("INSERT OR IGNORE INTO members VALUES (?, 'member', ?, ?)", user, r[0].name, now());
    this.log(by, "approved", user);
    return "added";
  }

  /** Людина більше не в коридорі: з будь-якої кімнати виходить одразу, дозволи й паролі забуваються. Її кімнати лишаються. */
  private forgetPerson(user: string) {
    this.sql.exec("DELETE FROM here WHERE user = ?", user);
    this.seenAt.delete(user);
    this.ensureRooms();
    const prev = this.sql.exec("SELECT room FROM whereat WHERE user = ?", user).toArray()[0]?.room as string | undefined;
    if (prev) this.leftRoom(user, prev);
    for (const t of ["whereat", "makers"]) this.sql.exec(`DELETE FROM ${t} WHERE user = ?`, user);
    for (const t of ["unlocked", "tries", "guests"]) this.sql.exec(`DELETE FROM ${t} WHERE user = ?`, user);
  }

  /** Видалити людину: виходить одразу, за старим посиланням не зайде. Повернути — roomUnban. */
  async roomRemove(by: string, user: string) {
    this.requireOwner(by);
    if (user === by) throw new HttpError(400, "owner");
    this.sql.exec("DELETE FROM members WHERE user = ?", user);
    this.sql.exec("DELETE FROM requests WHERE user = ?", user);
    this.forgetPerson(user);
    this.sql.exec("INSERT OR REPLACE INTO bans VALUES (?, ?, ?)", user, by, now());
    this.log(by, "removed", user);
  }

  /** «Дозволити знову»: людина повертається в коридор з тим самим псевдонімом. */
  async roomUnban(by: string, user: string): Promise<"added" | "full" | "none"> {
    this.requireOwner(by);
    if (!this.sql.exec("SELECT 1 FROM bans WHERE user = ?", user).toArray().length) return "none";
    if (this.peopleCount() >= MAX_ROOM_PEOPLE) return "full";
    this.sql.exec("DELETE FROM bans WHERE user = ?", user);
    this.sql.exec("INSERT OR IGNORE INTO members VALUES (?, 'member', '', ?)", user, now());
    if (!this.nick(user)) this.sql.exec("INSERT OR REPLACE INTO nicks VALUES (?, ?)", user, "…");
    this.log(by, "unbanned", user);
    return "added";
  }

  /** «Вийти назавжди»: повернутися можна лише за новим дозволом. */
  async roomLeave(user: string) {
    if (this.role(user) === "owner") throw new HttpError(400, "owner");
    this.sql.exec("DELETE FROM members WHERE user = ?", user);
    this.sql.exec("DELETE FROM nicks WHERE user = ?", user);
    this.forgetPerson(user);
  }

  async roomSetNick(user: string, nick: string) {
    if (!this.role(user)) throw new HttpError(403, "not_member");
    if (this.nickTaken(nick, user)) throw new HttpError(409, "nick_taken");
    this.sql.exec("INSERT OR REPLACE INTO nicks VALUES (?, ?)", user, nick);
  }

  /** Назва коридору (14) — лише адміністратор. Для старих програм /name перейменовує їхню кімнату. */
  async hallSetName(by: string, name: string) { this.requireOwner(by); this.set("name", name); }
  async roomSetName(by: string, name: string) { const l = this.legacyId(); if (!l) throw new HttpError(404, "no_room"); await this.roomEdit(by, l, name, null, undefined); }

  /** Радіо чи музика в кімнаті: адміністратор коридору або той, хто її створив. Телефони теж перевіряють, від кого команда. */
  async roomSetPlaying(by: string, playing: Record<string, unknown> | null, room?: string) {
    const id = room ?? this.legacyId();
    if (!id) throw new HttpError(404, "no_room");
    this.requireManage(id, by);
    this.sql.exec("UPDATE rooms SET playing = ? WHERE id = ?", playing ? JSON.stringify({ ...playing, by }) : null, id);
  }

  async roomBoard(by: string, op: string, id: string, text: string) {
    this.requireOwner(by);
    if (op === "add") {
      const n = this.sql.exec("SELECT COUNT(*) AS n FROM board").one().n as number;
      if (n >= ROOM_BOARD_MAX) throw new HttpError(409, "board_full");
      this.sql.exec("INSERT OR REPLACE INTO board VALUES (?, ?, ?)", id, now(), text);
    } else if (op === "edit") this.sql.exec("UPDATE board SET text = ? WHERE id = ?", text, id);
    else if (op === "delete") this.sql.exec("DELETE FROM board WHERE id = ?", id);
    else throw new HttpError(400, "bad_op");
  }

  /** «Покликати всіх» — не частіше ніж раз на 5 хвилин. Повертає, кого кликати (кого зараз немає в цій кімнаті). */
  async roomCallAll(by: string, room?: string): Promise<string[]> {
    this.requireOwner(by);
    const id = room ?? this.legacyId();
    if (!id || !this.roomRow(id)) throw new HttpError(404, "no_room");
    const last = Number(this.get("call_all") ?? 0);
    if (now() - last < ROOM_CALL_EVERY) throw new HttpError(429, "too_often", String(Math.ceil((ROOM_CALL_EVERY - (now() - last)) / 1000)));
    this.set("call_all", String(now()));
    const present = new Set(this.presentIn(id));
    return (await this.memberIds()).filter((u) => u !== by && !present.has(u));
  }

  /** Старі програми (12, 13): «я тут» = у першій кімнаті. З паролем — треба оновити програму. */
  async roomHere(user: string, inside: boolean): Promise<{ changed: boolean; here: string[]; room: string | null }> {
    if (!this.role(user)) throw new HttpError(403, "not_member");
    const l = this.legacyId();
    const before = new Set(this.presentIds());
    if (inside) {
      if (!l) throw new HttpError(403, "update_required");
      const cur = this.whereMap().get(user);
      if (cur === l) { this.touch(user, false); if ((await this.ctx.storage.getAlarm()) === null) await this.ctx.storage.setAlarm(now() + 60_000); }
      else {
        const r = await this.roomEnter(user, l, null);
        if (r.result === "full") throw new HttpError(409, "room_full");
        if (r.result !== "ok") throw new HttpError(403, "update_required");
      }
    } else await this.roomExit(user);
    const after = this.presentIds();
    const changed = before.size !== after.length || after.some((u) => !before.has(u));
    return { changed, here: after, room: l };
  }

  /** Для будильника: хто зник. Сповіщення розсилає сам будильник. */
  async roomSweep(): Promise<{ id: string | null; gone: { user: string; room: string | null }[]; here: string[]; members: string[] }> {
    const t = now();
    const gone: { user: string; room: string | null }[] = [];
    const where = new Map(this.sql.exec("SELECT user, room FROM whereat").toArray().map((r) => [r.user as string, r.room as string]));
    for (const r of this.sql.exec("SELECT user, ts FROM here").toArray()) {
      const u = r.user as string;
      const last = Math.max(r.ts as number, this.seenAt.get(u) ?? 0);
      if (t - last >= ROOM_HERE_TTL) { gone.push({ user: u, room: where.get(u) ?? null }); await this.roomExit(u); }
    }
    return { id: this.get("id"), gone, here: this.presentIds(), members: await this.memberIds() };
  }

  /** Лише для перевірок на комп'ютері (TEST_HOOKS): телефон наче замовк ms тому, потім той самий будильник. */
  async roomTestAge(user: string, ms: number) {
    const t = this.seenAt.get(user); if (t) this.seenAt.set(user, t - ms);
    this.sql.exec("UPDATE here SET ts = ts - ? WHERE user = ?", ms, user);
    await this.alarm();
  }

  async roomIsBanned(user: string) { return this.sql.exec("SELECT 1 FROM bans WHERE user = ?", user).toArray().length > 0; }

  async roomNick(user: string) { return this.nick(user); }

  /** Знак «хтось зайшов, вийшов чи зник» усім прийнятим. where — хто в якій кімнаті; here — для старих програм. */
  async presence(event: string, user: string, room: string | null, to?: string[]) {
    await this.roomBroadcast({
      kind: "room_presence", room: this.get("id"), sub: room, event, user, nick: this.nick(user),
      here: this.presentIds(), where: Object.fromEntries(this.whereMap()), name: room ? await this.roomName(room) : "",
    }, to);
  }

  async alarm() {
    if (this.get("kind") !== "room") return;
    const r = await this.roomSweep();
    if (this.whereMap().size) await this.ctx.storage.setAlarm(now() + 60_000);
    if (r.gone.length && r.id) {
      // Решті — той самий знак, що й на звичайний вихід: людина зникла, місце звільнилося.
      for (const g of r.gone) await this.presence("gone", g.user, g.room, r.members);
    }
  }

  /** Службовий знак кожному прийнятому (не зашифрований: у ньому немає тексту розмови). */
  async roomBroadcast(event: Record<string, unknown>, to?: string[]) {
    const list = to ?? (await this.memberIds());
    const n = this.env.JURISDICTION ? this.env.MAILBOX.jurisdiction(this.env.JURISDICTION as DurableObjectJurisdiction) : this.env.MAILBOX;
    await Promise.all(list.map((u) => n.get(n.idFromName(u)).deliver({ id: randomId(12), sender: "server", type: 100, body: JSON.stringify(event) }, true).catch(() => null)));
  }

  async wipe() {
    await this.ctx.storage.deleteAll();
  }
}
