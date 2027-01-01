# Ластівка

Безкоштовний месенджер для Android. Ним користуються незрячі люди з екранним диктором Ніка та їхні рідні.

- Усі чати зашифровані від телефона до телефона (бібліотека [vodozemac](https://github.com/matrix-org/vodozemac) від Matrix: Olm для чатів на двох, Megolm для груп).
- Номер телефону і пошта не потрібні.
- Кожна дія доступна з екранним диктором.

## Папки

- `android/` — програма (Kotlin). `android/core` — ядро без Android (шифрування, сервер, сховище), `android/app` — екрани.
- `crypto/` — обгортка над vodozemac (Rust), з неї збирається `liblastivka_crypto.so`.
- `server/` — сервер для Cloudflare Workers (Durable Objects, SQLite, лише Євросоюз).
- `docs/` — завдання, стан робіт, питання, ліцензії, команди для Ніки.
- `tools/` — збірка без Android Studio, перевірки.

## Збірка

Потрібні: JDK 17+, Gradle 8, Rust, пакунки Ubuntu Android SDK з d8 (змінна ANDROID_HOME), `aapt apksigner zipalign android-framework-res clang lld`.

```
tools/build-crypto-android.sh          # бібліотека шифрування для телефонів
cd android && gradle :app:apk           # build/lastivka-N.apk
tools/test-all.sh                       # усі перевірки (сервер запускається на цьому комп'ютері)
```

Номер збірки й адреса сервера — в `android/gradle.properties`.

## Сервер

```
cd server && npm install && npx wrangler deploy
```

Для власника є файл `server/windows/vstanovyty-server.bat`, який ставить сервер на його акаунт Cloudflare.

© 2027 Volodymyr Shubynets. Усі права застережено. Умови — у файлі LICENSE. Ліцензії чужих бібліотек — у docs/licenzii.md.
