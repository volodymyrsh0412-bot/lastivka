// Зб. 10, пункт 8: листи з кодом через змінну службу пошти. Ключ — лише в секретах сервера.
// Поки ключа немає, пошта вимкнена: програма ховає пункт «Електронна пошта», а вхід через Google працює.
import type { Env } from "./env";

export function emailEnabled(env: Env): boolean {
  return !!(env.EMAIL_API_KEY && env.EMAIL_FROM && env.EMAIL_HMAC_SECRET);
}

/** Відбиток адреси: HMAC-SHA256 із секретом сервера. Самої адреси сервер не зберігає. */
export async function emailHmac(env: Env, email: string): Promise<string> {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(env.EMAIL_HMAC_SECRET ?? ""), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const sig = await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(email.trim().toLowerCase()));
  return [...new Uint8Array(sig)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

export function cleanEmail(v: unknown): string | null {
  const s = String(v ?? "").trim();
  if (s.length < 5 || s.length > 200 || !/^[^\s@<>"]+@[^\s@<>"]+\.[^\s@<>"]+$/.test(s)) return null;
  return s;
}

const WARN = "Вводьте пароль лише в самій програмі. Ми ніколи не просимо його або код у повідомленнях, дзвінках чи на сайтах.";

/** Надсилає код. EMAIL_PROVIDER: resend (типово) або brevo. true — лист прийнято службою. */
export async function sendCode(env: Env, to: string, code: string): Promise<boolean> {
  const subject = `Код Ластівки: ${code}`;
  const text = `Ваш код для входу в Ластівку: ${code}\n\nКод діє 10 хвилин. Якщо це не ви, нічого не робіть: без коду в ваш акаунт не ввійти.\n\n${WARN}`;
  if (env.TEST_HOOKS === "1" && env.EMAIL_API_KEY === "test") return true; // перевірки на комп'ютері: лист не йде
  try {
    if ((env.EMAIL_PROVIDER ?? "resend") === "brevo") {
      const r = await fetch("https://api.brevo.com/v3/smtp/email", {
        method: "POST", headers: { "api-key": env.EMAIL_API_KEY!, "content-type": "application/json" },
        body: JSON.stringify({ sender: { email: env.EMAIL_FROM, name: "Ластівка" }, to: [{ email: to }], subject, textContent: text }),
      });
      return r.ok;
    }
    const r = await fetch("https://api.resend.com/emails", {
      method: "POST", headers: { Authorization: `Bearer ${env.EMAIL_API_KEY}`, "content-type": "application/json" },
      body: JSON.stringify({ from: `Ластівка <${env.EMAIL_FROM}>`, to: [to], subject, text }),
    });
    return r.ok;
  } catch {
    return false;
  }
}
