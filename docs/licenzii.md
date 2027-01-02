# Чужі бібліотеки, картинки і звуки

## Бібліотеки

| Що | Навіщо | Ліцензія |
|---|---|---|
| vodozemac (Matrix.org) | шифрування Olm і Megolm | Apache 2.0 |
| RustCrypto: argon2, chacha20poly1305, sha2 | копії, головний пароль | MIT або Apache 2.0 |
| jni (Rust) | зв'язок Rust і Kotlin | MIT або Apache 2.0 |
| serde, serde_json, base64, rand, zeroize (Rust) | службове | MIT або Apache 2.0 |
| Kotlin stdlib (JetBrains) | мова програми | Apache 2.0 |
| OkHttp, Okio (Square) | з'єднання з сервером | Apache 2.0 |
| org.json | розбір JSON у перевірках | JSON License (лише в перевірках, у програму не входить) |
| Robolectric | перевірка екранів на комп'ютері (у програму не входить) | MIT |
| Cloudflare Workers, wrangler | сервер | Apache 2.0 / MIT |
| Бібліотеки Android (android-all з Maven Central) | лише для збірки, у програму не входять | Apache 2.0 |

## Значки кнопок

Material Icons від Google, ліцензія Apache 2.0. Джерело: github.com/google/material-design-icons.
Використано: chat, call, group, settings, add, search, mic, send, attach_file, videocam, arrow_back,
more_vert, close, lock, person_add, share, content_copy, sms, play_arrow, pause, check, done_all,
schedule, error, photo, insert_drive_file, download, push_pin, volume_off, reply, edit, delete,
forward, block, flag, cloud, vpn_key, fingerprint, info, help, backup, person, photo_camera,
call_missed, visibility, phone_missed. Файли SVG лежать в `art/icons/`.

## WebRTC (дзвінки, розділ 2 завдання 0.6)

Бібліотека `io.github.webrtc-sdk:android:137.7151.05` з Maven Central (збірка проєкту WebRTC від
webrtc-sdk). Ліцензія BSD-3-Clause (Copyright The WebRTC project authors), разом із ліцензіями
сторонніх частин WebRTC (BoringSSL, libvpx, opus, libyuv тощо — усі вільні, BSD/ISC/OpenSSL).
У програму кладуться лише classes.jar і бібліотеки .so для arm64-v8a, armeabi-v7a і x86_64.

Нові значки Material Symbols (Apache 2.0, як і решта): skip_previous, skip_next, replay_10, forward_10,
speed, save_alt, headset, call_end, mic_off, volume_up, flip_camera_android, system_update.

## Малюнки «Ластівки»

Значок (три варіанти), малюнок привітального екрана, силует для сповіщень і смужка вишивки
намальовані для «Ластівки» (файл `art/swallow.py`, код малює їх фігурами). Автор: Claude для проєкту «Ластівка».
Ліцензія та сама, що й у коду програми. Чужих картинок немає.

## Звуки

Чужих звуків немає. Сигнал перед записом голосового — стандартний тон Android (ToneGenerator).

## Звуки (збірка 10)

Звуки «початок запису», «голосове надіслано», «текст надіслано» і «друкарська машинка» (`snd_rec_start.wav`,
`snd_voice_sent.wav`, `snd_sent.wav`, `snd_typing.wav`) не взяті з чужих наборів: їх синтезує скрипт
`tools/make_sounds.py` з простих синусоїд і шуму. Вони належать Ластівці, як і решта коду.

## Значки (збірка 11)

Дзвіночок «Сповіщення» (`ic_notifications.xml`), папка (`ic_folder.xml`) і стрілки журналу дзвінків
(`ic_call_made.xml`, `ic_call_received.xml`, `ic_call_missed.xml`) — з Material Icons від Google,
ліцензія Apache 2.0 (https://github.com/google/material-design-icons). Значок «Перемкнути» (`ic_swap.xml`) — теж Material Icons («swap_vert»).

- coat-of-arms (Islomjon Ergashev), MIT: обрис тризуба в темі «Тризуб» (перетворено на точки у Scenes.kt). Текст ліцензії в програмі: res/raw/license_mit_coat.txt.
- Мелодії mel_*.wav і решта тем — власні (tools/make_melodies.py, Scenes.kt).

## Емодзі (12, ніч)

Назви емодзі п'ятьма мовами (uk, ru, en, pl, de), слова для пошуку і розділи панелі взято з відкритих даних Unicode:
- CLDR annotations і annotationsDerived — https://github.com/unicode-org/cldr-json (cldr-annotations-full, cldr-annotations-derived-full);
- emoji-test.txt (Emoji 16.0) — https://github.com/unicode-org/unicodetools (unicodetools/data/emoji/16.0/emoji-test.txt).

Ліцензія: Unicode License V3 (Copyright © Unicode, Inc.). Текст ліцензії в програмі: res/raw/license_unicode.txt, рядок у «Про програму».
З них зроблено таблицю `assets/emoji/emoji.tsv` скриптом `tools/make_emoji.py`. Самі знаки малює шрифт телефона;
показуються лише ті, які він уміє намалювати (Paint.hasGlyph). З коду Ніки нічого не взято.
Значок кнопки «Емодзі» (`ic_mood.xml`) намальований тут. Рухи «Рухомих емодзі» — свій код (EmojiMotion у Emoji.kt),
чужих анімацій і стікерів немає.
