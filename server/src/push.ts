// Сповіщення через Firebase Cloud Messaging. Надсилається лише порожній сигнал
// «є нове» без тексту й імені: телефон сам забирає зашифроване повідомлення.
// Працює, лише якщо власник поклав ключ сервісного акаунта Firebase у секрет FCM_SERVICE_ACCOUNT.

import type { Env } from "./env";
import { b64encode } from "./util";

let cached: { token: string; exp: number; project: string } | null = null;

function b64url(data: Uint8Array | string): string {
  const bytes = typeof data === "string" ? new TextEncoder().encode(data) : data;
  return b64encode(bytes).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

function pemToDer(pem: string): Uint8Array {
  const body = pem.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const bin = atob(body);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function accessToken(env: Env) {
  if (cached && cached.exp > Date.now() + 60_000) return cached;
  const sa = JSON.parse(env.FCM_SERVICE_ACCOUNT!);
  const iat = Math.floor(Date.now() / 1000);
  const header = b64url(JSON.stringify({ alg: "RS256", typ: "JWT" }));
  const claim = b64url(JSON.stringify({
    iss: sa.client_email, scope: "https://www.googleapis.com/auth/firebase.messaging",
    aud: "https://oauth2.googleapis.com/token", iat, exp: iat + 3600,
  }));
  const key = await crypto.subtle.importKey("pkcs8", pemToDer(sa.private_key), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const sig = new Uint8Array(await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, new TextEncoder().encode(`${header}.${claim}`)));
  const res = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: `grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Ajwt-bearer&assertion=${header}.${claim}.${b64url(sig)}`,
  });
  if (!res.ok) throw new Error("fcm token " + res.status);
  const j = (await res.json()) as { access_token: string; expires_in: number };
  cached = { token: j.access_token, exp: Date.now() + j.expires_in * 1000, project: sa.project_id };
  return cached;
}

/** Повертає код відповіді Google: 404 — телефон більше не отримує сигналів (програму видалено чи перевстановлено). */
export async function sendPush(env: Env, deviceToken: string, kind: string): Promise<number> {
  const t = await accessToken(env);
  const res = await fetch(`https://fcm.googleapis.com/v1/projects/${t.project}/messages:send`, {
    method: "POST",
    headers: { authorization: `Bearer ${t.token}`, "content-type": "application/json" },
    body: JSON.stringify({ message: { token: deviceToken, data: { t: kind }, android: { priority: "high", ttl: "86400s" } } }),
  });
  return res.status;
}
