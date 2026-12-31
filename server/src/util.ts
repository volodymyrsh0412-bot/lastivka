// Допоміжні функції сервера «Ластівки».

export class HttpError extends Error {
  constructor(public status: number, public code: string, public detail?: string) {
    super(code);
  }
}

export function json(data: unknown, status = 200, headers: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(data), {
    status,
    headers: { "content-type": "application/json; charset=utf-8", "cache-control": "no-store", ...headers },
  });
}

export function b64encode(bytes: ArrayBuffer | Uint8Array): string {
  const u = bytes instanceof Uint8Array ? bytes : new Uint8Array(bytes);
  let s = "";
  for (let i = 0; i < u.length; i++) s += String.fromCharCode(u[i]);
  return btoa(s);
}

export function b64decode(s: string): Uint8Array {
  const clean = s.replace(/-/g, "+").replace(/_/g, "/");
  const pad = clean.length % 4 === 0 ? "" : "=".repeat(4 - (clean.length % 4));
  const bin = atob(clean + pad);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export async function sha256(data: string | Uint8Array): Promise<Uint8Array> {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
  return new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
}

export async function sha256b64(data: string | Uint8Array): Promise<string> {
  return b64encode(await sha256(data));
}

export function randomId(bytes = 16): string {
  const u = new Uint8Array(bytes);
  crypto.getRandomValues(u);
  const alphabet = "abcdefghijkmnpqrstuvwxyz23456789";
  let out = "";
  for (const b of u) out += alphabet[b % alphabet.length];
  return out;
}

export function timingSafeEqual(a: string, b: string): boolean {
  if (a.length !== b.length) return false;
  let r = 0;
  for (let i = 0; i < a.length; i++) r |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return r === 0;
}

export async function verifyEd25519(publicKeyB64: string, message: string, sigB64: string): Promise<boolean> {
  try {
    const key = await crypto.subtle.importKey("raw", b64decode(publicKeyB64), { name: "Ed25519" }, false, ["verify"]);
    return await crypto.subtle.verify("Ed25519", key, b64decode(sigB64), new TextEncoder().encode(message));
  } catch {
    return false;
  }
}

/** Перевірка доказу роботи: sha256(challenge + ":" + nonce) починається з bits нульових бітів. */
export async function checkPow(challenge: string, nonce: string, bits: number): Promise<boolean> {
  const h = await sha256(`${challenge}:${nonce}`);
  let need = bits;
  for (const byte of h) {
    if (need <= 0) return true;
    if (need >= 8) {
      if (byte !== 0) return false;
      need -= 8;
    } else {
      return byte >> (8 - need) === 0;
    }
  }
  return need <= 0;
}

export function cleanName(raw: unknown, max = 64): string {
  if (typeof raw !== "string") throw new HttpError(400, "bad_name");
  const s = raw.replace(/[\u0000-\u001f\u007f]/g, "").replace(/\s+/g, " ").trim();
  if (s.length < 1 || s.length > max) throw new HttpError(400, "bad_name");
  return s;
}

const TRANSLIT: Record<string, string> = {
  а: "a", б: "b", в: "v", г: "h", ґ: "g", д: "d", е: "e", є: "ie", ж: "zh", з: "z", и: "y", і: "i", ї: "i", й: "i",
  к: "k", л: "l", м: "m", н: "n", о: "o", п: "p", р: "r", с: "s", т: "t", у: "u", ф: "f", х: "kh", ц: "ts", ч: "ch",
  ш: "sh", щ: "shch", ь: "", ю: "iu", я: "ia", "'": "", "’": "", ы: "y", э: "e", ё: "io", ъ: "",
};

/** Ім'я для входу латиницею: «Володимир» → «volodymyr». */
export function handleBase(name: string): string {
  let out = "";
  for (const ch of name.toLowerCase()) {
    if (TRANSLIT[ch] !== undefined) out += TRANSLIT[ch];
    else if (/[a-z0-9]/.test(ch)) out += ch;
    else if (ch === " " || ch === "-" || ch === "_") out += "_";
  }
  out = out.replace(/_+/g, "_").replace(/^_|_$/g, "").slice(0, 20);
  return out.length >= 3 ? out : "user" + out;
}

export function checkHandle(raw: unknown): string {
  if (typeof raw !== "string") throw new HttpError(400, "bad_handle");
  const h = raw.trim().toLowerCase().replace(/^@/, "");
  if (!/^[a-z0-9_]{4,32}$/.test(h)) throw new HttpError(400, "bad_handle");
  return h;
}

export function now(): number {
  return Date.now();
}

export const DAY = 24 * 3600 * 1000;
