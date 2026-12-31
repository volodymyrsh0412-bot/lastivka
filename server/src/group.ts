// Група: хто в ній і хто адміністратор. Текст повідомлень сервер не бачить,
// він лише розсилає зашифроване повідомлення кожному учасникові.

import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env";
import { HttpError, now } from "./util";

export type Role = "owner" | "admin" | "member";
const MAX_MEMBERS = 200;

export class Group extends DurableObject<Env> {
  sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
      CREATE TABLE IF NOT EXISTS members (user TEXT PRIMARY KEY, role TEXT, name TEXT, joined INTEGER);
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

  async create(id: string, owner: string, ownerName: string, name: string) {
    if (this.get("id")) throw new HttpError(409, "exists");
    this.set("id", id);
    this.set("name", name);
    this.set("created", String(now()));
    this.sql.exec("INSERT INTO members VALUES (?, 'owner', ?, ?)", owner, ownerName, now());
    return this.info();
  }

  async info() {
    if (!this.get("id")) return null;
    return {
      id: this.get("id"),
      name: this.get("name"),
      about: this.get("about") ?? "",
      only_admins_write: this.get("only_admins_write") === "1",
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

  async memberIds(): Promise<string[]> {
    return this.sql.exec("SELECT user FROM members").toArray().map((r) => r.user as string);
  }

  async add(by: string | null, users: { id: string; name: string }[]) {
    if (by !== null) this.requireAdmin(by);
    const count = this.sql.exec("SELECT COUNT(*) AS n FROM members").one().n as number;
    if (count + users.length > MAX_MEMBERS) throw new HttpError(409, "group_full");
    for (const u of users) this.sql.exec("INSERT OR IGNORE INTO members VALUES (?, 'member', ?, ?)", u.id, u.name, now());
    return this.info();
  }

  async remove(by: string, user: string) {
    const target = this.role(user);
    if (!target) return this.info();
    if (by !== user) {
      this.requireAdmin(by);
      if (target === "owner") throw new HttpError(403, "owner");
      if (target === "admin" && this.role(by) !== "owner") throw new HttpError(403, "not_owner");
    }
    this.sql.exec("DELETE FROM members WHERE user = ?", user);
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
    if (byRole !== "owner" && !(byRole === "admin" && role === "admin")) throw new HttpError(403, "not_owner");
    if (this.role(user) === "owner") throw new HttpError(403, "owner");
    this.sql.exec("UPDATE members SET role = ? WHERE user = ?", role, user);
    return this.info();
  }

  async update(by: string, p: { name?: string; about?: string; only_admins_write?: boolean }) {
    this.requireAdmin(by);
    if (p.name) this.set("name", p.name);
    if (p.about !== undefined) this.set("about", p.about.slice(0, 300));
    if (p.only_admins_write !== undefined) this.set("only_admins_write", p.only_admins_write ? "1" : "0");
    return this.info();
  }

  async setInvite(by: string, hash: string | null) {
    this.requireAdmin(by);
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
