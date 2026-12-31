// Зашифрований файл (голосове, фото, документ). Сервер не має ключа,
// тож бачить лише набір байтів. Файл живе не довше 30 днів.

import { DurableObject } from "cloudflare:workers";
import type { Env } from "./env";
import { DAY, HttpError, now } from "./util";

const CHUNK = 1024 * 1024; // рядок SQLite у Durable Object — до 2 МБ
export const MAX_BLOB = 50 * 1024 * 1024;
const TTL = 30 * DAY;

export class Blob extends DurableObject<Env> {
  sql: SqlStorage;

  constructor(ctx: DurableObjectState, env: Env) {
    super(ctx, env);
    this.sql = ctx.storage.sql;
    this.sql.exec(`
      CREATE TABLE IF NOT EXISTS meta (k TEXT PRIMARY KEY, v TEXT);
      CREATE TABLE IF NOT EXISTS chunks (n INTEGER PRIMARY KEY, data BLOB);
    `);
  }

  private get(k: string) {
    const r = this.sql.exec("SELECT v FROM meta WHERE k = ?", k).toArray();
    return r.length ? (r[0].v as string) : null;
  }

  async put(owner: string, body: ReadableStream<Uint8Array>, declared: number) {
    if (this.get("owner")) throw new HttpError(409, "exists");
    if (declared > MAX_BLOB) throw new HttpError(413, "too_big");
    const reader = body.getReader();
    let buf = new Uint8Array(0);
    let n = 0;
    let total = 0;
    const flush = (data: Uint8Array) => {
      this.sql.exec("INSERT INTO chunks (n, data) VALUES (?, ?)", n++, data);
    };
    for (;;) {
      const { done, value } = await reader.read();
      if (value) {
        total += value.length;
        if (total > MAX_BLOB) {
          this.sql.exec("DELETE FROM chunks");
          throw new HttpError(413, "too_big");
        }
        const merged = new Uint8Array(buf.length + value.length);
        merged.set(buf);
        merged.set(value, buf.length);
        buf = merged;
        while (buf.length >= CHUNK) {
          flush(buf.slice(0, CHUNK));
          buf = buf.slice(CHUNK);
        }
      }
      if (done) break;
    }
    if (buf.length) flush(buf);
    this.sql.exec("INSERT OR REPLACE INTO meta VALUES ('owner', ?), ('size', ?), ('created', ?)", owner, String(total), String(now()));
    await this.ctx.storage.setAlarm(now() + TTL);
    return { size: total, expires: now() + TTL };
  }

  async size() {
    const s = this.get("size");
    return s === null ? null : Number(s);
  }

  async chunk(n: number): Promise<ArrayBuffer | null> {
    const r = this.sql.exec("SELECT data FROM chunks WHERE n = ?", n).toArray();
    return r.length ? (r[0].data as ArrayBuffer) : null;
  }

  async count() {
    return this.sql.exec("SELECT COUNT(*) AS n FROM chunks").one().n as number;
  }

  async remove(by: string) {
    if (this.get("owner") !== by) throw new HttpError(403, "not_owner");
    await this.ctx.storage.deleteAll();
  }

  async alarm() {
    await this.ctx.storage.deleteAll();
  }
}
