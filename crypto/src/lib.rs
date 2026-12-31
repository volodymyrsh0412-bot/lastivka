//! Ластівка: тонка обгортка над vodozemac (Olm і Megolm від Matrix).
//!
//! Власного шифрування тут немає. Усе шифрування повідомлень робить
//! бібліотека vodozemac. Копії шифруються Argon2id + XChaCha20-Poly1305
//! з бібліотек RustCrypto.
//!
//! Програма викликає одну функцію `call(method, json)` і отримує JSON.
//! Стан (акаунт, сесії) не зберігається тут: він повертається зашифрованим
//! ключем pickle_key, і програма тримає його у своїй базі.

use base64::engine::general_purpose::STANDARD as B64;
use base64::Engine;
use serde_json::{json, Value};
use sha2::{Digest, Sha512};
use vodozemac::megolm::{
    GroupSession, GroupSessionPickle, InboundGroupSession, InboundGroupSessionPickle,
    MegolmMessage, SessionConfig as MegolmConfig, SessionKey,
};
use vodozemac::olm::{
    Account, AccountPickle, OlmMessage, PreKeyMessage, Session, SessionConfig, SessionPickle,
};
use vodozemac::{Curve25519PublicKey, Ed25519PublicKey, Ed25519Signature};
use zeroize::Zeroize;

type R = Result<Value, String>;

fn s<'a>(a: &'a Value, k: &str) -> Result<&'a str, String> {
    a.get(k).and_then(|v| v.as_str()).ok_or_else(|| format!("missing {k}"))
}

fn key32(a: &Value) -> Result<[u8; 32], String> {
    let raw = B64.decode(s(a, "key")?).map_err(|e| e.to_string())?;
    if raw.len() != 32 {
        return Err("key must be 32 bytes".into());
    }
    let mut k = [0u8; 32];
    k.copy_from_slice(&raw);
    Ok(k)
}

fn load_account(a: &Value, k: &[u8; 32]) -> Result<Account, String> {
    let p = AccountPickle::from_encrypted(s(a, "account")?, k).map_err(|e| e.to_string())?;
    Ok(Account::from_pickle(p))
}

fn load_session(a: &Value, k: &[u8; 32]) -> Result<Session, String> {
    let p = SessionPickle::from_encrypted(s(a, "session")?, k).map_err(|e| e.to_string())?;
    Ok(Session::from_pickle(p))
}

fn olm_from_parts(t: u64, body: &str) -> Result<OlmMessage, String> {
    let raw = B64.decode(body).map_err(|e| e.to_string())?;
    OlmMessage::from_parts(t as usize, &raw).map_err(|e| e.to_string())
}

fn account_new(a: &Value) -> R {
    let k = key32(a)?;
    let acc = Account::new();
    let ik = acc.identity_keys();
    Ok(json!({
        "account": acc.pickle().encrypt(&k),
        "ed25519": ik.ed25519.to_base64(),
        "curve25519": ik.curve25519.to_base64(),
    }))
}

fn account_info(a: &Value) -> R {
    let k = key32(a)?;
    let acc = load_account(a, &k)?;
    let ik = acc.identity_keys();
    Ok(json!({"ed25519": ik.ed25519.to_base64(), "curve25519": ik.curve25519.to_base64()}))
}

/// Створює одноразові ключі та запасний ключ і підписує їх.
fn account_keys(a: &Value) -> R {
    let k = key32(a)?;
    let mut acc = load_account(a, &k)?;
    let want = a.get("count").and_then(|v| v.as_u64()).unwrap_or(20) as usize;
    let have = acc.stored_one_time_key_count();
    if want > have {
        acc.generate_one_time_keys(want - have);
    }
    if acc.fallback_key().is_empty() || a.get("new_fallback").and_then(|v| v.as_bool()) == Some(true) {
        acc.generate_fallback_key();
    }
    let mut otks = serde_json::Map::new();
    for (id, key) in acc.one_time_keys() {
        let kb = key.to_base64();
        let sig = acc.sign(format!("lastivka-otk:{kb}")).to_base64();
        otks.insert(id.to_base64(), json!({"key": kb, "sig": sig}));
    }
    let mut fb = serde_json::Map::new();
    for (id, key) in acc.fallback_key() {
        let kb = key.to_base64();
        let sig = acc.sign(format!("lastivka-otk:{kb}")).to_base64();
        fb.insert(id.to_base64(), json!({"key": kb, "sig": sig}));
    }
    acc.mark_keys_as_published();
    Ok(json!({"account": acc.pickle().encrypt(&k), "otks": otks, "fallback": fb}))
}

fn account_sign(a: &Value) -> R {
    let k = key32(a)?;
    let acc = load_account(a, &k)?;
    Ok(json!({"sig": acc.sign(s(a, "message")?).to_base64()}))
}

fn verify(a: &Value) -> R {
    let key = Ed25519PublicKey::from_base64(s(a, "ed25519")?).map_err(|e| e.to_string())?;
    let sig = Ed25519Signature::from_base64(s(a, "sig")?).map_err(|e| e.to_string())?;
    Ok(json!({"ok": key.verify(s(a, "message")?.as_bytes(), &sig).is_ok()}))
}

fn outbound(a: &Value) -> R {
    let k = key32(a)?;
    let acc = load_account(a, &k)?;
    let their = Curve25519PublicKey::from_base64(s(a, "curve25519")?).map_err(|e| e.to_string())?;
    let otk = Curve25519PublicKey::from_base64(s(a, "otk")?).map_err(|e| e.to_string())?;
    let sess = acc.create_outbound_session(SessionConfig::version_2(), their, otk);
    Ok(json!({"session": sess.session_id(), "pickle": sess.pickle().encrypt(&k)}))
}

fn encrypt(a: &Value) -> R {
    let k = key32(a)?;
    let mut sess = load_session(a, &k)?;
    let msg = sess.encrypt(s(a, "plaintext")?);
    let (t, body) = msg.to_parts();
    Ok(json!({"pickle": sess.pickle().encrypt(&k), "type": t, "body": B64.encode(body)}))
}

fn inbound(a: &Value) -> R {
    let k = key32(a)?;
    let mut acc = load_account(a, &k)?;
    let their = Curve25519PublicKey::from_base64(s(a, "curve25519")?).map_err(|e| e.to_string())?;
    let raw = B64.decode(s(a, "body")?).map_err(|e| e.to_string())?;
    let pre = PreKeyMessage::from_bytes(&raw).map_err(|e| e.to_string())?;
    let res = acc.create_inbound_session(their, &pre).map_err(|e| e.to_string())?;
    let text = String::from_utf8(res.plaintext).map_err(|e| e.to_string())?;
    Ok(json!({
        "account": acc.pickle().encrypt(&k),
        "session": res.session.session_id(),
        "pickle": res.session.pickle().encrypt(&k),
        "plaintext": text,
    }))
}

fn prekey_info(a: &Value) -> R {
    let raw = B64.decode(s(a, "body")?).map_err(|e| e.to_string())?;
    let pre = PreKeyMessage::from_bytes(&raw).map_err(|e| e.to_string())?;
    Ok(json!({"session": pre.session_id(), "curve25519": pre.identity_key().to_base64()}))
}

fn decrypt(a: &Value) -> R {
    let k = key32(a)?;
    let mut sess = load_session(a, &k)?;
    let t = a.get("type").and_then(|v| v.as_u64()).ok_or("missing type")?;
    let msg = olm_from_parts(t, s(a, "body")?)?;
    let pt = sess.decrypt(&msg).map_err(|e| e.to_string())?;
    let text = String::from_utf8(pt).map_err(|e| e.to_string())?;
    Ok(json!({"pickle": sess.pickle().encrypt(&k), "plaintext": text}))
}

fn megolm_new(a: &Value) -> R {
    let k = key32(a)?;
    let g = GroupSession::new(MegolmConfig::version_2());
    Ok(json!({
        "pickle": g.pickle().encrypt(&k),
        "session": g.session_id(),
        "session_key": g.session_key().to_base64(),
    }))
}

fn megolm_encrypt(a: &Value) -> R {
    let k = key32(a)?;
    let p = GroupSessionPickle::from_encrypted(s(a, "pickle")?, &k).map_err(|e| e.to_string())?;
    let mut g = GroupSession::from_pickle(p);
    let m = g.encrypt(s(a, "plaintext")?);
    Ok(json!({
        "pickle": g.pickle().encrypt(&k),
        "body": m.to_base64(),
        "session_key": g.session_key().to_base64(),
    }))
}

fn megolm_key(a: &Value) -> R {
    let k = key32(a)?;
    let p = GroupSessionPickle::from_encrypted(s(a, "pickle")?, &k).map_err(|e| e.to_string())?;
    let g = GroupSession::from_pickle(p);
    Ok(json!({"session": g.session_id(), "session_key": g.session_key().to_base64(), "index": g.message_index()}))
}

fn megolm_inbound(a: &Value) -> R {
    let k = key32(a)?;
    let sk = SessionKey::from_base64(s(a, "session_key")?).map_err(|e| e.to_string())?;
    let g = InboundGroupSession::new(&sk, MegolmConfig::version_2());
    Ok(json!({"pickle": g.pickle().encrypt(&k), "session": g.session_id()}))
}

fn megolm_decrypt(a: &Value) -> R {
    let k = key32(a)?;
    let p = InboundGroupSessionPickle::from_encrypted(s(a, "pickle")?, &k).map_err(|e| e.to_string())?;
    let mut g = InboundGroupSession::from_pickle(p);
    let m = MegolmMessage::from_base64(s(a, "body")?).map_err(|e| e.to_string())?;
    let d = g.decrypt(&m).map_err(|e| e.to_string())?;
    let text = String::from_utf8(d.plaintext).map_err(|e| e.to_string())?;
    Ok(json!({"pickle": g.pickle().encrypt(&k), "plaintext": text, "index": d.message_index}))
}

/// Код безпеки з двох ключів ed25519: 60 цифр групами по 5.
/// Обидва телефони отримують той самий код, бо ключі сортуються.
fn safety_code(a: &Value) -> R {
    let mut keys = [s(a, "a")?.to_string(), s(a, "b")?.to_string()];
    keys.sort();
    let mut h = Sha512::new();
    h.update(b"lastivka-safety-v1");
    for k in &keys {
        h.update((k.len() as u32).to_be_bytes());
        h.update(k.as_bytes());
    }
    let mut d = h.finalize().to_vec();
    for _ in 0..1023 {
        d = Sha512::digest(&d).to_vec();
    }
    let mut groups = Vec::new();
    for i in 0..12 {
        let c = &d[i * 5..i * 5 + 5];
        let n = ((c[0] as u64) << 32) | ((c[1] as u64) << 24) | ((c[2] as u64) << 16) | ((c[3] as u64) << 8) | c[4] as u64;
        groups.push(format!("{:05}", n % 100000));
    }
    Ok(json!({"code": groups.join(" ")}))
}

const ARGON_M: u32 = 64 * 1024; // 64 MiB
const ARGON_T: u32 = 3;
const ARGON_P: u32 = 1;

fn argon(password: &str, salt: &[u8], m: u32, t: u32) -> Result<[u8; 32], String> {
    use argon2::{Algorithm, Argon2, Params, Version};
    let params = Params::new(m, t, ARGON_P, Some(32)).map_err(|e| e.to_string())?;
    let a2 = Argon2::new(Algorithm::Argon2id, Version::V0x13, params);
    let mut out = [0u8; 32];
    a2.hash_password_into(password.as_bytes(), salt, &mut out).map_err(|e| e.to_string())?;
    Ok(out)
}

fn rand_bytes(n: usize) -> Vec<u8> {
    use rand::RngCore;
    let mut v = vec![0u8; n];
    rand::rngs::OsRng.fill_bytes(&mut v);
    v
}

/// Ключ для входу на сервер. Інша сіль, ніж у копії, тож сервер не може
/// отримати ключ копії з того, що бачить.
fn login_key(a: &Value) -> R {
    let salt = format!("lastivka-login-v1:{}", s(a, "user")?);
    let m = a.get("m").and_then(|v| v.as_u64()).unwrap_or(ARGON_M as u64) as u32;
    let mut k = argon(s(a, "password")?, salt.as_bytes(), m, ARGON_T)?;
    let out = B64.encode(k);
    k.zeroize();
    Ok(json!({"key": out}))
}

/// Шифрує копію головним паролем: Argon2id + XChaCha20-Poly1305.
/// Формат: "LSTB1" | m(4) | t(4) | salt(16) | nonce(24) | шифротекст.
fn backup_encrypt(a: &Value) -> R {
    use chacha20poly1305::aead::{Aead, KeyInit};
    use chacha20poly1305::{XChaCha20Poly1305, XNonce};
    let m = a.get("m").and_then(|v| v.as_u64()).unwrap_or(ARGON_M as u64) as u32;
    let data = B64.decode(s(a, "data")?).map_err(|e| e.to_string())?;
    let salt = rand_bytes(16);
    let nonce = rand_bytes(24);
    let mut k = argon(s(a, "password")?, &salt, m, ARGON_T)?;
    let cipher = XChaCha20Poly1305::new((&k).into());
    k.zeroize();
    let mut header = b"LSTB1".to_vec();
    header.extend_from_slice(&m.to_be_bytes());
    header.extend_from_slice(&ARGON_T.to_be_bytes());
    header.extend_from_slice(&salt);
    header.extend_from_slice(&nonce);
    let ct = cipher
        .encrypt(XNonce::from_slice(&nonce), chacha20poly1305::aead::Payload { msg: &data, aad: &header })
        .map_err(|_| "encrypt failed".to_string())?;
    header.extend_from_slice(&ct);
    Ok(json!({"blob": B64.encode(header)}))
}

fn backup_decrypt(a: &Value) -> R {
    use chacha20poly1305::aead::{Aead, KeyInit};
    use chacha20poly1305::{XChaCha20Poly1305, XNonce};
    let blob = B64.decode(s(a, "blob")?).map_err(|e| e.to_string())?;
    if blob.len() < 5 + 8 + 16 + 24 + 16 || &blob[..5] != b"LSTB1" {
        return Err("not a backup".into());
    }
    let m = u32::from_be_bytes(blob[5..9].try_into().unwrap());
    let t = u32::from_be_bytes(blob[9..13].try_into().unwrap());
    if m > 1024 * 1024 || t > 20 {
        return Err("bad params".into());
    }
    let salt = &blob[13..29];
    let nonce = &blob[29..53];
    let header = &blob[..53];
    let mut k = argon(s(a, "password")?, salt, m, t)?;
    let cipher = XChaCha20Poly1305::new((&k).into());
    k.zeroize();
    let pt = cipher
        .decrypt(XNonce::from_slice(nonce), chacha20poly1305::aead::Payload { msg: &blob[53..], aad: header })
        .map_err(|_| "wrong password".to_string())?;
    Ok(json!({"data": B64.encode(pt)}))
}

fn random(a: &Value) -> R {
    let n = a.get("n").and_then(|v| v.as_u64()).unwrap_or(32).min(1024) as usize;
    Ok(json!({"bytes": B64.encode(rand_bytes(n))}))
}

/// Єдина точка входу: метод і аргументи JSON, відповідь JSON
/// виду {"ok":true,...} або {"ok":false,"error":"..."}.
pub fn call(method: &str, args: &str) -> String {
    let a: Value = match serde_json::from_str(args) {
        Ok(v) => v,
        Err(e) => return json!({"ok": false, "error": e.to_string()}).to_string(),
    };
    let r = match method {
        "account_new" => account_new(&a),
        "account_info" => account_info(&a),
        "account_keys" => account_keys(&a),
        "account_sign" => account_sign(&a),
        "verify" => verify(&a),
        "outbound" => outbound(&a),
        "encrypt" => encrypt(&a),
        "inbound" => inbound(&a),
        "prekey_info" => prekey_info(&a),
        "decrypt" => decrypt(&a),
        "megolm_new" => megolm_new(&a),
        "megolm_encrypt" => megolm_encrypt(&a),
        "megolm_key" => megolm_key(&a),
        "megolm_inbound" => megolm_inbound(&a),
        "megolm_decrypt" => megolm_decrypt(&a),
        "safety_code" => safety_code(&a),
        "login_key" => login_key(&a),
        "backup_encrypt" => backup_encrypt(&a),
        "backup_decrypt" => backup_decrypt(&a),
        "random" => random(&a),
        "version" => Ok(json!({"version": env!("CARGO_PKG_VERSION"), "vodozemac": "0.9"})),
        _ => Err(format!("unknown method {method}")),
    };
    match r {
        Ok(Value::Object(mut m)) => {
            m.insert("ok".into(), Value::Bool(true));
            Value::Object(m).to_string()
        }
        Ok(v) => json!({"ok": true, "value": v}).to_string(),
        Err(e) => json!({"ok": false, "error": e}).to_string(),
    }
}

mod jni_glue {
    use jni::objects::{JClass, JString};
    use jni::sys::jstring;
    use jni::JNIEnv;

    #[no_mangle]
    pub extern "system" fn Java_ua_lastivka_core_crypto_NativeCrypto_call<'l>(
        mut env: JNIEnv<'l>,
        _class: JClass<'l>,
        method: JString<'l>,
        args: JString<'l>,
    ) -> jstring {
        let m: String = match env.get_string(&method) {
            Ok(s) => s.into(),
            Err(_) => return std::ptr::null_mut(),
        };
        let a: String = match env.get_string(&args) {
            Ok(s) => s.into(),
            Err(_) => return std::ptr::null_mut(),
        };
        let out = super::call(&m, &a);
        match env.new_string(out) {
            Ok(s) => s.into_raw(),
            Err(_) => std::ptr::null_mut(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn c(m: &str, a: Value) -> Value {
        let v: Value = serde_json::from_str(&call(m, &a.to_string())).unwrap();
        assert_eq!(v["ok"], true, "{m}: {v}");
        v
    }

    #[test]
    fn olm_roundtrip() {
        let key = B64.encode([7u8; 32]);
        let alice = c("account_new", json!({"key": key}));
        let bob = c("account_new", json!({"key": key}));
        let bk = c("account_keys", json!({"key": key, "account": bob["account"], "count": 5}));
        let (_, otk) = bk["otks"].as_object().unwrap().iter().next().unwrap();
        assert_eq!(c("verify", json!({"ed25519": bob["ed25519"], "message": format!("lastivka-otk:{}", otk["key"].as_str().unwrap()), "sig": otk["sig"]}))["ok"], true);
        let out = c("outbound", json!({"key": key, "account": alice["account"], "curve25519": bob["curve25519"], "otk": otk["key"]}));
        let e1 = c("encrypt", json!({"key": key, "session": out["pickle"], "plaintext": "Привіт"}));
        assert_eq!(e1["type"], 0);
        let inb = c("inbound", json!({"key": key, "account": bk["account"], "curve25519": alice["curve25519"], "body": e1["body"]}));
        assert_eq!(inb["plaintext"], "Привіт");
        assert_eq!(inb["session"], out["session"]);
        let e2 = c("encrypt", json!({"key": key, "session": inb["pickle"], "plaintext": "Як справи?"}));
        let d2 = c("decrypt", json!({"key": key, "session": e1["pickle"], "type": e2["type"], "body": e2["body"]}));
        assert_eq!(d2["plaintext"], "Як справи?");
        // той самий шифротекст удруге не розшифровується (захист від повтору)
        let again: Value = serde_json::from_str(&call("decrypt", &json!({"key": key, "session": d2["pickle"], "type": e2["type"], "body": e2["body"]}).to_string())).unwrap();
        assert_eq!(again["ok"], false);
    }

    #[test]
    fn megolm_roundtrip() {
        let key = B64.encode([1u8; 32]);
        let g = c("megolm_new", json!({"key": key}));
        let e0 = c("megolm_encrypt", json!({"key": key, "pickle": g["pickle"], "plaintext": "перше"}));
        let k1 = c("megolm_key", json!({"key": key, "pickle": e0["pickle"]}));
        assert_eq!(k1["index"], 1);
        let inb = c("megolm_inbound", json!({"key": key, "session_key": k1["session_key"]}));
        let e = c("megolm_encrypt", json!({"key": key, "pickle": e0["pickle"], "plaintext": "усім"}));
        let d = c("megolm_decrypt", json!({"key": key, "pickle": inb["pickle"], "body": e["body"]}));
        assert_eq!(d["plaintext"], "усім");
    }

    #[test]
    fn backup_password() {
        let blob = c("backup_encrypt", json!({"password": "пароль", "data": B64.encode(b"hello"), "m": 1024}));
        let d = c("backup_decrypt", json!({"password": "пароль", "blob": blob["blob"]}));
        assert_eq!(d["data"], B64.encode(b"hello"));
        let bad: Value = serde_json::from_str(&call("backup_decrypt", &json!({"password": "інший", "blob": blob["blob"]}).to_string())).unwrap();
        assert_eq!(bad["ok"], false);
    }

    #[test]
    fn safety_code_symmetric() {
        let a = c("safety_code", json!({"a": "x", "b": "y"}));
        let b = c("safety_code", json!({"a": "y", "b": "x"}));
        assert_eq!(a["code"], b["code"]);
        assert_eq!(a["code"].as_str().unwrap().len(), 71);
    }

    #[test]
    fn login_key_differs_by_user() {
        let a = c("login_key", json!({"user": "u1", "password": "p", "m": 1024}));
        let b = c("login_key", json!({"user": "u2", "password": "p", "m": 1024}));
        assert_ne!(a["key"], b["key"]);
    }
}
