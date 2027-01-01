// Сторінки сервера: запрошення, головна, правила приватності. Усе українською.

import type { Env } from "./env";

/** Куди веде «Завантажити»: явна адреса з налаштувань або останній випуск у lastivka-updates (розділ 11.6). */
export function downloadUrl(env: Env): string {
  if (env.DOWNLOAD_URL) return env.DOWNLOAD_URL;
  const r = env.UPDATES_REPO ?? "";
  return /^[A-Za-z0-9-]+\/lastivka-updates$/.test(r) ? `https://github.com/${r}/releases/latest/download/lastivka.apk` : "";
}

const STYLE = `
:root{color-scheme:light dark;--sky:#cfe8ff;--blue:#1a4fa0;--yellow:#f5c400;--text:#10233f;--bg:#f7fbff}
@media (prefers-color-scheme:dark){:root{--bg:#0e1622;--text:#e8f0fb;--sky:#16324f;--blue:#8db8ff}}
body{margin:0;font:18px/1.5 system-ui,sans-serif;background:var(--bg);color:var(--text)}
main{max-width:560px;margin:0 auto;padding:24px}
h1{font-size:28px;margin:8px 0 16px}
.btn{display:block;text-align:center;text-decoration:none;font-weight:600;padding:16px;margin:12px 0;border-radius:14px;min-height:24px;border:0;width:100%;font-size:18px;cursor:pointer}
.primary{background:var(--blue);color:#fff}
@media (prefers-color-scheme:dark){.primary{color:#0e1622}}
.second{background:var(--yellow);color:#10233f}
.pic{border-radius:18px;overflow:hidden;margin-bottom:8px}
`;

const PICTURE = `<svg class="pic" role="presentation" aria-hidden="true" viewBox="0 0 400 220" width="100%"><rect width="400" height="130" fill="#bfe3ff"/><rect y="130" width="400" height="90" fill="#f5c400"/><path d="M0 150 Q100 135 200 150 T400 150 V220 H0Z" fill="#e9b200"/><path d="M0 180 Q120 165 240 182 T400 178 V220 H0Z" fill="#d9a000"/><g transform="translate(200 78) rotate(-12)"><path d="M-70 4 Q-30 -26 0 -6 Q30 -26 70 -20 Q40 -6 20 6 L60 46 L18 16 L0 30 L-18 16 Q-40 14 -70 4Z" fill="#14213d"/><path d="M-6 -4 Q0 -12 8 -6 L4 4Z" fill="#c1440e"/><path d="M-10 6 Q0 20 12 8 L0 26Z" fill="#fff4dc"/></g></svg>`;

export function landingPage(env: Env, group = false, room = false): string {
  const download = downloadUrl(env);
  return `<!doctype html><html lang="uk"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Запрошення в Ластівку</title><style>${STYLE}</style></head><body><main>
${PICTURE}
<h1 id="title">Запрошення в Ластівку</h1>
<p id="text">Перевіряю запрошення…</p>
<a class="btn primary" id="open" href="#">Відкрити в Ластівці</a>
<a class="btn second" id="get" href="${download || "#"}">Завантажити Ластівку</a>
<button class="btn second" id="copy" type="button">Скопіювати запрошення</button>
<p>Якщо Ластівки ще немає: завантажте її, відкрийте і натисніть «Почати». Запрошення програма візьме сама, якщо ви його скопіювали. Або відкрийте це посилання ще раз після встановлення.</p>
<p><a href="/privacy">Правила приватності</a></p>
</main><script>
(async function(){
  var code = location.hash.slice(1);
  var t = document.getElementById('text');
  var isGroup = ${group ? "true" : "false"};
  var isRoom = ${room ? "true" : "false"};
  document.getElementById('open').href = 'lastivka://' + (isRoom ? 'room' : isGroup ? 'group' : 'invite') + '#' + code;
  document.getElementById('copy').onclick = function(){
    navigator.clipboard.writeText(location.href).then(function(){ t.textContent = 'Запрошення скопійовано. Тепер завантажте і відкрийте Ластівку.'; });
  };
  if (!code) { t.textContent = 'У посиланні немає запрошення.'; return; }
  var d = await crypto.subtle.digest('SHA-256', new TextEncoder().encode(code));
  var h = btoa(String.fromCharCode.apply(null, new Uint8Array(d))).replace(/\\+/g,'-').replace(/\\//g,'_').replace(/=+$/,'');
  try {
    var r = await fetch('/v1/invites/' + h); var j = await r.json();
    if (!j.valid) { t.textContent = 'Це запрошення вже використане або закінчилося. Попросіть нове.'; return; }
    t.textContent = j.kind === 'room' ? (j.inviter_name + ' запрошує вас у кімнату „' + j.name + '“.') : j.kind === 'group' ? (j.inviter_name + ' запрошує вас у групу «' + j.name + '».') : (j.inviter_name + ' запрошує вас поспілкуватися в Ластівці.');
  } catch (e) { t.textContent = 'Не вдалося перевірити запрошення. Спробуйте пізніше.'; }
})();
</script></body></html>`;
}

/** Доповнення 1 до 12: ключа Google на сервері ще немає — звичайна сторінка з поясненням, а не JSON. */
export function googleOffPage(): string {
  return `<!doctype html><html lang="uk"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Google Диск ще не налаштований</title><style>${STYLE}</style></head>
<body><main><h1>Google Диск ще не налаштований</h1>
<p>Власник сервера Ластівки ще не підключив Google. Тому вхід через Google і копії на Google Диску поки не працюють.</p>
<p>Копію листування можна зберегти файлом: у Ластівці відкрийте «Налаштування», «Пам’ять і копії», «Зберегти копію у файл».</p>
<p>Коли Google підключать, усе запрацює само, оновлювати програму не треба.</p>
<p>Цю сторінку можна закрити і повернутися в Ластівку.</p></main></body></html>`;
}

export function homePage(env: Env): string {
  return `<!doctype html><html lang="uk"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Ластівка</title><style>${STYLE}</style></head>
<body><main>${PICTURE}<h1>Ластівка</h1><p>Безкоштовний месенджер. Повідомлення шифруються на телефоні, і сервер не може їх прочитати.</p>
${downloadUrl(env) ? `<a class="btn primary" href="${downloadUrl(env)}">Завантажити</a>` : ""}<p><a href="/privacy">Правила приватності</a></p></main></body></html>`;
}

export function privacyPage(): string {
  return `<!doctype html><html lang="uk"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Правила приватності Ластівки</title><style>${STYLE}</style></head>
<body><main><h1>Правила приватності</h1>
<p><b>Що сервер не бачить.</b> Текст повідомлень, голосові, фото і файли шифруються на вашому телефоні. Сервер отримує лише зашифровані дані і не має ключа, щоб їх відкрити.</p>
<p><b>Що сервер бачить.</b> Ваше ім'я в Ластівці, ім'я для входу, відкриті ключі шифрування, список друзів і заблокованих, учасників груп. Сервер бачить, хто кому і коли надсилає повідомлення, і розмір повідомлення. Сервер бачить адресу IP під час запиту.</p>
<p><b>Дзвінки.</b> Ваші дзвінки зашифровані. Голос і відео шифруються на вашому телефоні, а розшифровуються лише на телефоні того, з ким ви говорите. Ні ми, ні сервер розмову не чуємо і не записуємо. Зазвичай розмова йде напряму між телефонами. Якщо мережа не дозволяє, вона йде через сервер-посередник (TURN компанії Cloudflare), теж зашифрована. Сервер знає, хто з ким обмінюється повідомленнями і коли, але не знає, про що ви говорите. Під час прямого дзвінка телефони бачать інтернет-адреси один одного. Відео йде лише напряму, без посередника. Дзвінок витрачає ваш інтернет. Журнал дзвінків лежить лише на телефоні.</p>
<p><b>Вітальня.</b> Голос у кімнаті шифрується на телефоні і йде напряму між телефонами тих, хто зараз у кімнаті, або через посередника (TURN), теж зашифрований. Сервер розмову не чує і не записує. Люди в кімнаті бачать інтернет-адреси (IP) одне одного, як під час дзвінка. Повідомлення чату кімнати зашифровані, як у групі. Сервер зберігає назву кімнати, псевдоніми, хто в кімнаті зараз, дошку оголошень і адресу радіостанції — їх він бачить. Адміністратор кімнати бачить ваше ім'я в Ластівці, інші люди — лише ваш псевдонім. Якщо в кімнаті грає радіо, ваш телефон сам з'єднується зі станцією, і станція бачить вашу адресу IP. Музику адміністратора телефони передають одне одному, сервер її не отримує.</p>
<p><b>Канали й групи.</b> Сервер зберігає налаштування групи (дозволи учасникам), заборони і журнал дій адміністраторів 90 днів. Якщо в каналі ввімкнено перегляди, сервер знає, хто з учасників переглянув який допис (лише номер допису, не текст).</p>
<p><b>Оновлення програми.</b> Раз на добу програма перевіряє на GitHub, чи є нова версія. GitHub бачить адресу IP, як і будь-який сайт.</p>
<p><b>Скільки зберігається.</b> Зашифроване повідомлення лежить на сервері, доки його не забере телефон друга, але не довше 30 днів. Файли — не довше 30 днів.</p>
<p><b>Номер телефону і пошта</b> не потрібні. Якщо ви входите через Google, сервер зберігає лише внутрішній номер вашого акаунта Google, щоб ви могли повернути акаунт на новому телефоні.</p>
<p><b>Копії на Google Диску</b> зашифровані вашим головним паролем. Ні сервер, ні Google їх прочитати не можуть.</p>
<p><b>Головний пароль</b> не передається на сервер. Сервер зберігає лише перевірочне значення, з якого пароль не можна отримати швидко, а кількість спроб входу обмежена.</p>
<p><b>Видалення акаунта</b> стирає на сервері ваше ім'я, ключі, друзів і повідомлення, що ще чекали доставки.</p>
<p><b>Шифрування</b> зроблене на бібліотеці vodozemac від Matrix. Незалежний фахівець ще не перевіряв саму Ластівку, тому ми не обіцяємо повної захищеності.</p>
<p><b>Скарги.</b> Якщо ви надсилаєте скаргу, сервер зберігає, на кого вона і ваш текст. Самих повідомлень сервер не отримує.</p>
<p><b>Фото профілю</b> бачать лише ваші друзі. Воно передається зашифрованим, як фото в чаті.</p>
<p><b>Місце на мапі</b> телефон визначає лише тоді, коли ви самі надсилаєте своє місце або натискаєте «Потрібна допомога». Дозвіл на місцезнаходження Ластівка питає лише тоді. Місце йде зашифрованим лише тим, кому ви його надсилаєте.</p>
<p><b>Кнопка «Потрібна допомога»</b> від початку вимкнена. Вона надсилає повідомлення лише людям, яких ви самі вибрали. Це не виклик 112.</p>
<p><b>Автовидалення</b> видаляє повідомлення на телефонах. Співрозмовник міг раніше скопіювати текст або сфотографувати екран, цього програма не може заборонити.</p>
<p><b>Групи й канали.</b> Сервер зберігає налаштування групи: повільний режим, хто заблокований, заявки на вступ і журнал дій адміністраторів (90 днів). Назви тем, опитування й коментарі шифруються, сервер бачить лише, що повідомлення є коментарем у каналі.</p>
<p><b>Скільки інтернету витратила програма</b> рахується лише на вашому телефоні й нікуди не надсилається.</p>
</main></body></html>`;
}
