#!/bin/bash
# Перевірка Ластівки на віртуальному телефоні (запускається у збірці на GitHub).
# Потрібно: запущений віртуальний телефон (adb), сервер на комп'ютері на порту 8799 (server/dev.sh),
# збірка для перевірки build/perevirka/lastivka-perevirka.apk (адреса сервера http://10.0.2.2:8799).
# Другий телефон — програма EmulatorPeer на комп'ютері. Звіт: build/perevirka/zvit.txt, знімки і журнал там само.
# Невдалий крок не зупиняє перевірку: його позначено, а кроки, що від нього залежать, пропущено з поясненням.
# MALYI=1 — лише перевірка малого екрана: до кожної кнопки можна догорнути.
set -u
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
OUT="$ROOT/build/perevirka"
START=$(date +%s)
PEER="$OUT/peer"
APK="$OUT/lastivka-perevirka.apk"
UI="${UI_CMD:-python3 $ROOT/tools/emulator/ui.py}"
mkdir -p "$OUT" "$PEER"
: > "$OUT/zvit.txt"
: > "$OUT/.failed"
CUR="підготовка"
N=0
FAILS=0

shot() { adb exec-out screencap -p > "$OUT/$(printf %02d $N)-$1.png" 2>/dev/null || true; }
ok() { echo "ПЕРЕВІРЕНО НА ВІРТУАЛЬНОМУ ТЕЛЕФОНІ: $CUR" | tee -a "$OUT/zvit.txt"; }
note() { echo "   $1" | tee -a "$OUT/zvit.txt"; }
# die усередині кроку: записує у звіт причину, увесь текст з екрана і останні помилки з журналу, завершує лише цей крок.
die() {
  echo "НЕ ВИЙШЛО: $CUR. $1" | tee -a "$OUT/zvit.txt"
  shot pomylka
  {
    echo "   --- Текст на екрані в цю мить:"
    $UI texts 2>&1 | sed 's/^/   | /'
    echo "   --- Останні помилки з журналу (logcat):"
    adb logcat -d '*:E' 2>/dev/null | tail -40 | sed 's/^/   ! /'
    echo "   ---"
  } >> "$OUT/zvit.txt"
  exit 1
}
alive() { dismiss_anr; $UI crash || die "Програма впала (див. padinnia.txt, logcat.txt і рядки вище)."; }
# Зб. 10, 12Б: програму відкриваємо через am start (не monkey); вікна «не відповідає» закриваємо кнопкою «Wait».
launch_app() { adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ua.lastivka.app/.WelcomeActivity >/dev/null 2>&1; }
in_app() { adb shell dumpsys window 2>/dev/null | grep -E "mCurrentFocus|mFocusedApp" | grep -q "ua.lastivka.app"; }
dismiss_anr() {
  for b in "Wait" "WAIT" "Зачекати" "ЗАЧЕКАТИ"; do
    if $UI has "$b" >/dev/null 2>&1 && adb shell dumpsys window 2>/dev/null | grep -q "Application Not Responding\|isn't responding\|не відповідає"; then $UI tap "$b" 5 >/dev/null 2>&1; note "закрито системне вікно «не відповідає» (кнопка «$b»)"; fi
  done
}
# Перед дотиком: Ластівка має бути на екрані. Якщо ні (наприклад, зайвий «Назад»), відкриваємо знову й кажемо про це у звіті.
ensure_app() { [ "${ALLOW_AWAY:-0}" = "1" ] && return; in_app && return; dismiss_anr; note "Ластівка була не на екрані — відкриваю знову"; launch_app; sleep 2; }
tap() { ensure_app; $UI tap "$1" "${2:-20}"; local r=$?; [ $r -eq 3 ] && die "Програма впала, коли шукали «$1»."; [ $r -ne 0 ] && die "Немає кнопки «$1» (гортали екран)."; alive; }
waitfor() { $UI wait "$1" "${2:-30}"; local r=$?; [ $r -eq 3 ] && die "Програма впала, поки чекали «$1»."; [ $r -ne 0 ] && die "На екрані не з'явилося «$1» (гортали екран)."; alive; }
peerpid() { cat "$OUT/.peerpid" 2>/dev/null; }
waitpeer() { local t=0; while [ ! -f "$PEER/$1" ]; do sleep 2; t=$((t + 2)); [ $t -gt "${2:-300}" ] && die "Другий телефон не дочекався кроку $1 (див. peer.log)."; kill -0 "$(peerpid)" 2>/dev/null || [ -f "$PEER/$1" ] || die "Другий телефон зупинився (див. peer.log)."; done; }
back() { adb shell input keyevent KEYCODE_BACK; sleep 1; alive; }
# Повернутися до списку чатів після невдалого кроку, щоб наступні кроки почалися з відомого місця.
home() {
  launch_app; sleep 3
  for _ in 1 2 3 4 5 6; do $UI has "вкладка 1 з 4" >/dev/null 2>&1 && break; adb shell input keyevent KEYCODE_BACK; sleep 1; done
  $UI tap "вкладка 1 з 4" 5 >/dev/null 2>&1 || true
}
# run "Назва" функція [залежить-від ...]: виконує крок у підоболонці; невдачу позначає і йде далі.
# Зб. 11, пункт 7: NABIR=short — короткий набір (Android 8 на малому екрані): встановлення, вхід, налаштування,
# листування, голосове, дзвінки без довгих очікувань. Повний набір — на Android 14.
SHORT=" s_install s_launch s_register s_password_later s_tabs s_settings s_invite s_receive s_send s_voice s_calls s_call_ui s_fg_services s_always s_call_bg "
run() {
  local name="$1" fn="$2"; shift 2
  if [ "$NABIR" = short ] && ! echo "$SHORT" | grep -q " $fn "; then echo "$fn" >> "$OUT/.short-skip"; touch "$PEER/skip-$fn"; return; fi
  N=$((N + 1)); CUR="$name"; echo "== $N. $CUR"
  for dep in "$@"; do
    if grep -qxF "$dep" "$OUT/.failed"; then
      echo "ПРОПУЩЕНО: $CUR — залежить від кроку «$dep», який не вийшов." | tee -a "$OUT/zvit.txt"
      echo "$fn" >> "$OUT/.failed"; touch "$PEER/skip-$fn"; return
    fi
  done
  ( "$fn" )
  if [ $? -ne 0 ]; then FAILS=$((FAILS + 1)); echo "$fn" >> "$OUT/.failed"; touch "$PEER/skip-$fn"; home; fi
}
# Відкрити чат з другим телефоном, хоч би де була програма.
open_petro() { home; tap "Петро"; waitfor "Привіт з перевірки" 30; }
finish() {
  kill "$(peerpid)" 2>/dev/null
  adb logcat -d > "$OUT/logcat.txt" 2>&1 || true
  [ -s "$OUT/.short-skip" ] && echo "Короткий набір: $(wc -l < "$OUT/.short-skip") кроків не запускалися тут, вони йдуть на Android 14." | tee -a "$OUT/zvit.txt"
  echo "Перевірка тривала: $(( ($(date +%s) - START) / 60 )) хв." | tee -a "$OUT/zvit.txt"
  if [ "$FAILS" -eq 0 ]; then echo "УСЕ ПРОЙШЛО" | tee -a "$OUT/zvit.txt"; echo "RESULT: OK" >> "$OUT/zvit.txt"
  else echo "НЕ ВИЙШЛО КРОКІВ: $FAILS (подробиці вище)" | tee -a "$OUT/zvit.txt"; echo "RESULT: FAIL" >> "$OUT/zvit.txt"; fi
  exit 0
}

s_install() {
  adb install -r -g "$APK" > "$OUT/install.txt" 2>&1 || die "$(tail -1 "$OUT/install.txt")"
  ok
}

s_launch() {
  launch_app
  waitfor "Почати" 60; alive; shot pryvitannia; ok
}

s_register() {
  tap "Почати"
  $UI field 1 || die "Немає поля для імені."
  $UI type "Tester"
  tap "Далі"
  # Акаунт створено, коли з'явився екран головного пароля.
  waitfor "Головний пароль" 90; shot parol
  ok
}

# «Пізніше» на екрані пароля (кнопка внизу: waitfor і tap гортають екран).
s_password_later() {
  waitfor "Пізніше" 30
  tap "Пізніше"
  # Питання «Отримувати повідомлення одразу?» — відповідаємо «Так», щоб перевірити й сповіщення.
  if $UI wait "одразу" 15; then shot pytannia-odrazu; tap "Так"; fi
  waitfor "вкладка 1 з 4" 30; shot chaty; ok
}

s_tabs() {
  for t in "вкладка 2 з 4" "вкладка 3 з 4" "вкладка 4 з 4" "вкладка 1 з 4"; do tap "$t"; shot "vkladka"; done
  ok
}

s_settings() {
  tap "вкладка 4 з 4"
  for s in "кілька слів про себе" "Звук, вібрація" "Хто бачить" "Розмір тексту" "Швидкість, гучність" "Копія на Google" "головний пароль, пристрої" "Читати вголос, команди" "Українська" "Інструкція, написати нам"; do
    if $UI has "$s"; then tap "$s"; shot "nalashtuvannia"; back
    elif [ "$s" = "Читати вголос, команди" ]; then note "розділ «Ніка» видно лише тоді, коли Ніка встановлена — це не помилка"
    else note "немає розділу: $s"; fi
  done
  $UI has "Пошук у налаштуваннях" || die "Немає пошуку в налаштуваннях."
  # Нові екрани 0.3: пам'ять на телефоні, «Потрібна допомога».
  tap "Копія на Google"; tap "Пам’ять на телефоні"; waitfor "Разом" 20; shot pamiat; back; back
  tap "Хто бачить"; tap "Потрібна допомога"; waitfor "Це не виклик 112" 10; shot dopomoha; back; back
  tap "вкладка 1 з 4"
  ok
}

s_saved() {
  tap "Збережене"
  $UI field 1 || die "Немає поля повідомлення в «Збереженому»."
  $UI type "note 12345 ok"
  tap "Надіслати"
  waitfor "note 12345 ok" 10; shot zberezhene
  back
  ok
}

s_invite() {
  (cd "$ROOT/android" && gradle -q :core:emulatorPeer -Pserver=http://127.0.0.1:8799 -Pdir="$PEER") > "$OUT/peer.log" 2>&1 &
  echo $! > "$OUT/.peerpid"
  waitpeer invite.txt 240
  CODE=$(sed 's/.*#//' "$PEER/invite.txt")
  adb shell am start -a android.intent.action.VIEW -d "lastivka://invite#$CODE" ua.lastivka.app >/dev/null
  waitfor "Прийняти" 30; shot zaproshennia
  tap "Прийняти"
  waitpeer friend.ok 120; ok
}

s_receive() {
  waitpeer sent.ok 120
  waitfor "Петро" 90; shot chat-u-spysku
  tap "Петро"
  waitfor "Привіт з перевірки" 60; waitfor "Голосове, " 60; shot chat; ok
}

s_voice_tap() {
  open_petro
  tap "Голосове, "
  sleep 3; alive; shot holosove-dotyk
  # Пошкоджений файл: має з'явитися пояснення, а не падіння.
  if $UI has "Добре"; then tap "Добре"; fi
  alive
  ok
}

s_more() {
  open_petro
  tap "Додатково"
  waitfor "Пошук у чаті" 10; $UI has "Автовидалення" || die "Немає «Автовидалення» в меню."; shot dodatkovo
  back
  ok
}

s_send() {
  open_petro
  $UI field 1 || die "Немає поля повідомлення."
  $UI type "reply 555 ok"
  tap "Надіслати"
  waitpeer got-text.ok 120; ok
}

s_voice() {
  open_petro
  # Спосіб 1 (зб. 10): подвійний дотик починає запис, другий подвійний дотик одразу надсилає, без меню.
  tap "Голосове повідомлення"
  waitfor "Надіслати голосове" 10
  sleep 4; shot zapys
  tap "Надіслати голосове" 10
  waitpeer got-voice.ok 120; shot holosove
  $UI has "Прослухати" && die "Після другого подвійного дотику з'явилося меню, а мало одразу надіслатися."
  $UI has "Голосове повідомлення" || die "Після надсилання немає кнопки «Голосове повідомлення»."
  note "спосіб 1: запис і одразу надсилання — друге голосове отримав другий телефон"
  # Спосіб 2: утримання — запис іде, поки тримаєте; відпустили — вибір «Надіслати», «Прослухати», «Записати знову», «Видалити».
  $UI hold "Голосове повідомлення" 7 || die "Немає кнопки «Голосове повідомлення» для утримання."
  waitfor "Записати знову" 10; shot vybir-pislia-utrymannia
  $UI has "Видалити" || die "У виборі немає «Видалити»."
  tap "Прослухати"; sleep 2; alive
  waitfor "Записати знову" 10
  tap "Надіслати" 10
  waitpeer got-voice2.ok 120
  note "спосіб 2: утримання, відпускання, вибір, «Прослухати», «Надіслати» — голосове отримав другий телефон"
  note "не перевірено тут: довге натискання через диктор (на віртуальному телефоні диктора немає)"
  # Своє голосове: подвійний дотик грає, угорі з'являється плеєр; «Закрити плеєр» його ховає.
  if $UI has "Ви, Голосове"; then tap "Ви, Голосове"; sleep 2; alive
    if $UI wait "Закрити плеєр" 15; then shot pleier; tap "Швидкість"; tap "Закрити плеєр"; alive; else note "плеєр угорі не з'явився"; fi
  fi
  ok
}

# Зб. 10, 13Д: два голосові підряд подвійним дотиком. Кожне записуємо по 4 секунди; якщо початок обрізано
# (наприклад, запис почався пізно), тривалість буде помітно менша. Чи не потрапив у запис щиглик чи диктор,
# тут не перевірити: на віртуальному телефоні мікрофон не чує динаміка і диктора немає.
s_voice2() {
  open_petro
  for n in 1 2; do
    tap "Голосове повідомлення"
    waitfor "Надіслати голосове" 10
    sleep 4
    tap "Надіслати голосове" 10
    waitfor "Голосове повідомлення" 15
  done
  waitpeer got-voice4.ok 120
  D=$(cat "$PEER/voice-durations.txt" 2>/dev/null)
  note "тривалості всіх голосових у мілісекундах: $D (останні два записано по 4 секунди)"
  for d in $(echo "$D" | awk '{print $(NF-1), $NF}'); do
    [ "$d" -lt 3000 ] && die "Голосове підряд коротше за 3 секунди ($d мс): схоже, обрізано початок."
  done
  ok
}

s_closed() {
  adb shell input keyevent KEYCODE_HOME; sleep 2
  ALLOW_AWAY=1
  touch "$PEER/closed.ok"
  waitpeer sent-closed.ok 60
  T=0; until adb shell dumpsys notification --noredact 2>/dev/null | grep -q "ua.lastivka.app"; do sleep 3; T=$((T + 3)); [ $T -gt 90 ] && die "Сповіщення не прийшло за 90 секунд."; done
  shot spovishchennia; ok
}

s_group() {
  launch_app; sleep 3; alive
  while $UI has "Назад"; do back; done
  touch "$PEER/reopened.ok"
  waitpeer group.ok 120
  waitfor "Перевірна група" 90
  tap "Перевірна група"
  waitfor "Всім привіт у групі" 60; shot hrupa
  $UI field 1 || die "Немає поля повідомлення в групі."
  $UI type "group 777 ok"
  tap "Надіслати"
  waitpeer got-group.ok 120
  tap "Додатково"; waitfor "Теми" 10; shot hrupa-dodatkovo; back
  ok
}

s_calls() {
  open_petro
  # Вихідний: екран дзвінка, другий телефон відхиляє.
  tap "Голосовий виклик"; call_explain_ok
  waitfor "Петро" 20; shot dzvinok-vykhidnyi
  waitpeer call-rejected.ok 200
  waitfor "відхиляє дзвінок" 30; shot dzvinok-vidkhyleno
  sleep 4
  # Вхідний: дзвонить другий телефон і кладе слухавку — у журналі «Пропущений».
  touch "$PEER/call-in.go"
  waitpeer call-in.ok 60
  waitfor "Вхідний дзвінок" 60; shot dzvinok-vkhidnyi
  $UI has "Прийняти" || die "На екрані вхідного дзвінка немає «Прийняти»."
  $UI has "Відповісти повідомленням" || die "Немає «Відповісти повідомленням»."
  waitpeer call-missed.ok 60
  sleep 5; home
  tap "вкладка 2 з 4"
  waitfor "Пропущений" 20; shot zhurnal-dzvinkiv
  $UI has "Вихідний" || $UI has "Відхилено співрозмовником" || note "у журналі немає вихідного дзвінка"
  ok
}

# Нові екрани 0.6: теми, пошук у чаті, «Про програму» і ліцензії.
s_new_screens() {
  home
  tap "Перевірна група"
  tap "Додатково"; tap "Теми"; waitfor "Теми: Перевірна група" 10; shot temy; back
  tap "Додатково"; tap "Пошук у чаті"
  $UI field 1 || die "Немає поля пошуку."
  $UI type "grupi"
  tap "Знайти"; waitfor "Знайдено" 10; shot poshuk; back
  home
  tap "вкладка 4 з 4"; tap "Про програму"
  waitfor "Volodymyr Shubynets" 10; shot pro-prohramu
  tap "Ліцензії бібліотек"; waitfor "WebRTC" 10; shot litsenzii
  ok
}

# Виправлення: вибрана мелодія одразу видна в списку видів, і після перезапуску програми теж.
s_ringtone() {
  home
  tap "вкладка 4 з 4"; tap "Звук, вібрація"; tap "Мелодії"
  tap "Особисті"
  tap "Вибрати зі звуків телефона"
  local NAME; NAME=$($UI ringtone) || die "Не відкрилося вікно вибору мелодії."
  [ -n "$NAME" ] || die "Не вдалося вибрати мелодію."
  note "вибрано мелодію: $NAME"
  sleep 2; back
  waitfor "$NAME" 10; shot melodiia-v-spysku
  adb shell am force-stop ua.lastivka.app; sleep 2
  home
  tap "вкладка 4 з 4"; tap "Звук, вібрація"; tap "Мелодії"
  waitfor "$NAME" 10 || die "Після перезапуску в списку немає мелодії «$NAME»."
  shot melodiia-pislia-perezapusku
  ok
}

# 11.7 Оновлення: стара версія сама оновлюється до нової (той самий ключ), листування лишається.
s_update() {
  local NEW="$OUT/lastivka-perevirka-nova.apk" D="$OUT/onovlennia"
  [ -f "$NEW" ] || die "Немає другої пробної збірки lastivka-perevirka-nova.apk."
  [ -n "${NOVA:-}" ] || die "Не задано номер нової збірки (NOVA)."
  mkdir -p "$D"; cp "$NEW" "$D/lastivka.apk"
  printf '{"version":%s,"name":"%s","size":%s,"sha256":"%s","apk":"lastivka.apk","notes":"Перевірка оновлення"}' \
    "$NOVA" "$NOVA" "$(stat -c %s "$D/lastivka.apk")" "$(sha256sum "$D/lastivka.apk" | cut -d' ' -f1)" > "$D/version.json"
  (cd "$D" && exec python3 -m http.server 8798 --bind 127.0.0.1) > "$OUT/onovlennia.log" 2>&1 &
  echo $! > "$OUT/.httppid"; sleep 2
  # Дозвіл «Встановлювати невідомі програми» дає людина в налаштуваннях; на віртуальному телефоні — командою.
  adb shell appops set ua.lastivka.app REQUEST_INSTALL_PACKAGES allow
  home
  tap "вкладка 4 з 4"; tap "Інструкція, написати нам"
  tap "Перевірити оновлення"
  waitfor "Оновлення Ластівки" 30; shot onovlennia-ye
  tap "Оновити"
  # Android питає «Оновити цю програму?» (англійською на віртуальному телефоні: Update / Install).
  local T=0 done=0
  while [ $T -lt 90 ]; do
    for b in "Update" "UPDATE" "Install" "INSTALL" "Оновити" "Встановити"; do
      if $UI has "$b" >/dev/null 2>&1 && adb shell dumpsys window 2>/dev/null | grep -q "packageinstaller\|PackageInstaller"; then $UI tap "$b" 5 >/dev/null 2>&1; fi
    done
    if adb shell dumpsys package ua.lastivka.app 2>/dev/null | grep -q "versionCode=$NOVA "; then done=1; break; fi
    sleep 3; T=$((T + 3))
  done
  kill "$(cat "$OUT/.httppid")" 2>/dev/null
  [ $done -eq 1 ] || die "Нова версія $NOVA не встановилася за 90 секунд."
  home
  tap "Збережене"
  waitfor "note 12345 ok" 20 || die "Після оновлення зникло повідомлення в «Збереженому»."
  shot pislia-onovlennia
  ok
}

# Малий екран: кожен екран налаштувань догортаємо до кінця; кнопка за краєм — помилка.
s_small() {
  local bad=0
  $UI reach "Чати" || bad=1
  tap "вкладка 4 з 4"
  $UI reach "Налаштування" | tee -a "$OUT/zvit.txt"; [ "${PIPESTATUS[0]}" -ne 0 ] && bad=1
  for s in "кілька слів про себе" "Звук, вібрація" "Хто бачить" "Розмір тексту" "Голосові й медіа" "Копія на Google" "головний пароль, пристрої" "Читати вголос, команди" "Інструкція, написати нам"; do
    if $UI has "$s"; then
      $UI tap "$s" 10 || { note "немає розділу: $s"; continue; }
      shot "malyi"
      $UI reach "$s" | tee -a "$OUT/zvit.txt"; [ "${PIPESTATUS[0]}" -ne 0 ] && bad=1
      back
    else note "немає розділу: $s"; fi
  done
  tap "вкладка 1 з 4"
  tap "Збережене"; $UI reach "Чат «Збережене»" | tee -a "$OUT/zvit.txt"; [ "${PIPESTATUS[0]}" -ne 0 ] && bad=1; back
  [ $bad -eq 0 ] || die "На малому екрані деякі кнопки не догорнути (список вище)."
  ok
}

# Пояснення про дзвінки з'являється один раз перед першим дзвінком (зб. 10, пункт 7).
call_explain_ok() { if $UI wait "Як захищені дзвінки" 3 >/dev/null 2>&1; then shot poiasnennia-dzvinky; note "перед першим дзвінком показано пояснення «Як захищені дзвінки»"; $UI tap "Зрозуміло" 5; fi; }

# Зб. 10, 12А: служби на передньому плані не мають класти програму.
s_fg_services() {
  open_petro
  # Голосове до кінця, потім дзвінок.
  if $UI has "Ви, Голосове"; then tap "Ви, Голосове"; sleep 8; alive; note "своє голосове прослухано до кінця"; else note "свого голосового в чаті немає"; fi
  tap "Голосовий виклик"; call_explain_ok
  sleep 2; alive
  $UI tap "Завершити" 10 || note "«Завершити» не знайдено"
  sleep 4; alive; note "дзвінок після голосового — без падіння"
  # Дзвінок і одразу «Завершити».
  home; open_petro
  tap "Голосовий виклик"; call_explain_ok
  $UI tap "Завершити" 5 || true
  sleep 5; alive; note "дзвінок, одразу завершений, — без падіння"
  # Голосове на 1 секунду.
  home; open_petro
  tap "Голосове повідомлення"
  sleep 1
  $UI tap "Надіслати голосове" 5 || true
  sleep 4; alive; note "голосове на 1 секунду — без падіння"
  ok
}

# ---------------- зб. 10: сповіщення, дзвінки у фоні, замкнена Ластівка
say() { echo "$2" > "$PEER/say-$1.go"; waitpeer "say-$1.ok" 60; }
# Чекає сповіщення з текстом і перевіряє, що воно зі звуком (канал має мелодію, а не «без звуку»).
notif_sound() {
  local text="$1" t=0 rec=""
  while [ $t -lt "${2:-120}" ]; do
    rec=$(adb shell dumpsys notification --noredact 2>/dev/null | tr -d '\r' | awk -v T="$text" '/NotificationRecord\(/{ if (f) { print b; exit } b=$0; f=0; next } { b=b"\n"$0; if (index($0,T)) f=1 } END { if (f) print b }')
    [ -n "$rec" ] && break
    sleep 3; t=$((t + 3))
  done
  [ -n "$rec" ] || die "Сповіщення «$text» не прийшло за ${2:-120} с."
  echo "$rec" > "$OUT/spovishchennia-$N.txt"
  if echo "$rec" | grep -qiE "sound= ?(content|file|android\.resource)"; then note "сповіщення «$text» прийшло, канал зі звуком"
  else die "Сповіщення «$text» прийшло, але без звуку (див. spovishchennia-$N.txt)."; fi
}
clear_notifs() { adb shell cmd notification cancel_all ua.lastivka.app >/dev/null 2>&1 || adb shell service call notification 1 >/dev/null 2>&1 || true; }

s_always() {
  home
  tap "вкладка 4 з 4"; tap "Звук, вібрація"
  waitfor "Стан сповіщень" 10; shot stan-spovishchen
  $UI has "Перевірити сповіщення" || die "Немає кнопки «Перевірити сповіщення»."
  if ! $UI desc "Завжди на зв’язку" | grep -q "увімкнено\|checked"; then tap "Завжди на зв’язку"; fi
  # Пояснення про батарею і системне питання.
  if $UI wait "Працювати без обмежень батареї" 8; then shot batareia; tap "Продовжити"; sleep 2
    for b in "Allow" "ALLOW" "Дозволити" "ДОЗВОЛИТИ"; do $UI has "$b" >/dev/null 2>&1 && { $UI tap "$b" 5; break; }; done
  else note "пояснення про батарею не з'явилося (можливо, обмеження вже знято)"; fi
  sleep 2
  adb shell dumpsys deviceidle whitelist 2>/dev/null | grep -q ua.lastivka.app && note "обмеження батареї знято" || { note "обмеження батареї не знято через вікно — знімаю командою"; adb shell dumpsys deviceidle whitelist +ua.lastivka.app >/dev/null; }
  # Пробне сповіщення через 10 секунд.
  clear_notifs
  tap "Перевірити сповіщення"
  adb shell input keyevent KEYCODE_HOME
  notif_sound "Пробне сповіщення" 40
  ok
}

s_bg5() {
  clear_notifs
  adb shell input keyevent KEYCODE_HOME; sleep 1; adb shell input keyevent KEYCODE_SLEEP
  note "програма у фоні, екран вимкнено, чекаю 5 хвилин"
  sleep 300
  adb shell dumpsys deviceidle force-idle >/dev/null 2>&1 || true
  say bg5 "Perevirka pislia 5 khvylyn"
  notif_sound "Perevirka pislia 5 khvylyn" 120
  adb shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
  adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard 2>/dev/null || adb shell input keyevent 82
  ok
}

s_netdrop() {
  clear_notifs
  adb shell input keyevent KEYCODE_HOME
  adb shell svc wifi disable; adb shell svc data disable
  note "інтернет вимкнено"; sleep 25
  say net "Perevirka pislia obryvu"
  sleep 5
  adb shell svc wifi enable; adb shell svc data enable
  note "інтернет увімкнено"
  notif_sound "Perevirka pislia obryvu" 120
  ok
}

s_reboot() {
  clear_notifs
  adb reboot
  adb wait-for-device
  local t=0; until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 3; t=$((t + 3)); [ $t -gt 240 ] && die "Телефон не ввімкнувся за 4 хвилини."; done
  sleep 20; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard 2>/dev/null || adb shell input keyevent 82
  note "телефон перезавантажено, програму не відкривали"
  say boot "Perevirka pislia perezavantazhennia"
  notif_sound "Perevirka pislia perezavantazhennia" 180
  ok
}

s_call_bg() {
  home
  adb shell input keyevent KEYCODE_HOME; sleep 1; adb shell input keyevent KEYCODE_SLEEP; sleep 5
  echo go > "$PEER/callme-bg.go"; waitpeer callme-bg.ok 60
  waitfor "Вхідний дзвінок" 40 || die "Вхідний дзвінок не з'явився на вимкненому екрані."
  shot dzvinok-na-vymknenomu-ekrani
  $UI has "Прийняти" || die "Немає «Прийняти»."
  tap "Відхилити"
  waitpeer hangup-bg.ok 60
  note "вхідний у фоні з вимкненим екраном з'явився, «Відхилити» спрацювало ($(cat "$PEER/hangup-bg.ok"))"
  ok
}

# Зб. 11, пункт 2: виклик на заблокованому телефоні, який «довго лежав» (режим глибокого сну Android — Doze).
# Ластівці дозволено працювати у фоні без обмежень (як після кнопки з першого запуску). Справжні 30 хвилин не чекаємо:
# Android сам уміє одразу перевести телефон у глибокий сон (force-idle).
s_call_doze() {
  home
  adb shell dumpsys deviceidle whitelist +ua.lastivka.app >/dev/null 2>&1
  adb shell input keyevent KEYCODE_HOME; sleep 1; adb shell input keyevent KEYCODE_SLEEP; sleep 3
  adb shell dumpsys deviceidle force-idle >/dev/null 2>&1
  note "стан сну: $(adb shell dumpsys deviceidle get deep 2>/dev/null | tr -d '\r')"
  sleep 20
  echo go > "$PEER/callme-doze.go"; waitpeer callme-doze.ok 60
  waitfor "Вхідний дзвінок" 45 || { adb shell dumpsys deviceidle unforce >/dev/null 2>&1; die "У глибокому сні вхідний дзвінок не з'явився."; }
  adb shell dumpsys power 2>/dev/null | grep -q "mWakefulness=Awake" && note "екран увімкнувся" || note "екран, схоже, не увімкнувся"
  shot dzvinok-hlybokyi-son
  $UI has "Прийняти" || die "Немає «Прийняти» на заблокованому екрані."
  tap "Відхилити"
  waitpeer hangup-doze.ok 60
  adb shell dumpsys deviceidle unforce >/dev/null 2>&1
  note "не перевірено тут: чи чути мелодію і ім'я (на віртуальному телефоні звуку не чути); справжні 30 хвилин не чекали"
  ok
}

s_call_ui() {
  open_petro
  # Вихідний: поки другий телефон не відповідає, на екрані є «Вимкнути мікрофон».
  echo go > "$PEER/offbase-mute.go"; waitpeer offbase-mute.ok 30
  tap "Голосовий виклик"; call_explain_ok
  waitfor "Вимкнути мікрофон" 20; shot dzvinok-knopky
  local before after
  before=$($UI desc "Вимкнути мікрофон"); tap "Вимкнути мікрофон"; after=$($UI desc "Вимкнути мікрофон")
  note "до: $(echo "$before" | head -1 | tr -d '\n'), після: $(echo "$after" | head -1 | tr -d '\n')"
  echo "$after" | head -1 | grep -q "увімкнено" || die "Після «Вимкнути мікрофон» кнопка не показує «увімкнено»."
  [ "$(echo "$before" | tail -1)" = "$(echo "$after" | tail -1)" ] || die "Кнопка «Вимкнути мікрофон» змістилася."
  note "кнопка на тому самому місці, змінився лише стан (що фокус диктора лишається, перевірено тестом на комп'ютері)"
  tap "Завершити"; sleep 3
  # Скасування під час підготовки: «Голосовий виклик» і одразу «Завершити».
  home; open_petro
  echo go > "$PEER/offbase-cancel.go"; waitpeer offbase-cancel.ok 30
  $UI tap "Голосовий виклик" 10 || die "Немає «Голосовий виклик»."; call_explain_ok
  local st; st=$($UI texts | grep -m1 -E "Готую дзвінок|Дзвоню|Виклик" || true)
  $UI tap "Завершити" 5 || die "Немає «Завершити»."
  note "завершено, коли на екрані було: ${st:-невідомо}"
  echo go > "$PEER/offers-cancel.go"; waitpeer offers-cancel.ok 40
  note "у другого телефона: $(cat "$PEER/offers-cancel.ok")"
  grep -q "open=0" "$PEER/offers-cancel.ok" || die "Після скасування в другого телефона лишився незавершений дзвінок."
  ok
}

# Зб. 10, 14Г: після кожного кінця дзвінка режим звуку звичайний (програма пише в журнал, що каже сам Android),
# гучність музики та сама. Чи справді музика грає голосно, на віртуальному телефоні не почути.
music_vol() { adb shell media volume --stream 3 --get 2>/dev/null | grep -o "volume is [0-9]*" | tr -dc 0-9; }
audio_normal() {
  sleep 5
  local l; l=$(adb logcat -d -s LastivkaAudio:I 2>/dev/null | grep "mode=" | tail -1)
  note "$1: ${l#*: }"
  echo "$l" | grep -q "mode=0" || die "$1: після дзвінка режим звуку не звичайний ($l)."
  echo "$l" | grep -q "speaker=true" && die "$1: після дзвінка лишився ввімкнений динамік."
  echo "$l" | grep -q "sco=true" && die "$1: після дзвінка лишився ввімкнений Bluetooth SCO."
  echo "$l" | grep -q "adm=true" && die "$1: модуль звуку WebRTC не звільнено."
  adb logcat -d -s LastivkaAudio:I 2>/dev/null | grep -q "again mode=" && note "$1: через секунду режим ще був не звичайний, програма повернула його вдруге ($(adb logcat -d -s LastivkaAudio:I | grep after-again | tail -1 | sed 's/.*: //'))"
  local v; v=$(music_vol)
  [ -z "$MUSIC0" ] || [ -z "$v" ] || [ "$v" = "$MUSIC0" ] || die "$1: гучність музики змінилася ($MUSIC0 → $v)."
  adb logcat -c 2>/dev/null
}

s_call_sound() {
  MUSIC0=$(music_vol); note "гучність музики до дзвінків: ${MUSIC0:-невідомо}"
  adb logcat -c 2>/dev/null
  # 1. Виклик і відмова: спершу «З'єдную», на знак «дзвоню» — «Дзвоню» (гудки), потім відмова (короткі гудки).
  open_petro
  echo reject > "$PEER/ring-a.go"
  tap "Голосовий виклик"; call_explain_ok
  waitpeer ring-a.ok 60
  waitfor "Дзвонить" 15 || die "Після знака «дзвоню» на екрані немає «Дзвонить»."
  shot dzvinok-dzvoniu-hudky
  waitpeer ring-a-rejected.ok 30
  waitfor "відхиляє дзвінок" 20
  audio_normal "виклик і відмова"
  # 2. Виклик без знака «дзвоню» (наче стара програма): за 8 с — «Телефон співрозмовника поки не відповідає».
  home; open_petro
  tap "Голосовий виклик"; call_explain_ok
  waitfor "поки не відповідає" 25 || die "Без знака «дзвоню» немає «Телефон співрозмовника поки не відповідає»."
  shot dzvinok-bez-znaka
  # 3. Вийти на головний екран і назад: сповіщення «Триває дзвінок» і смужка вгорі в Ластівці.
  adb shell input keyevent KEYCODE_HOME; sleep 3
  adb shell dumpsys notification --noredact 2>/dev/null | grep -q "Триває дзвінок" || die "На головному екрані немає сповіщення «Триває дзвінок»."
  note "сповіщення «Триває дзвінок» є"
  launch_app; sleep 3
  while $UI has "Назад"; do back; done
  waitfor "Триває дзвінок" 10 || die "У Ластівці немає смужки «Триває дзвінок»."
  shot smuzhka-dzvinka
  tap "Триває дзвінок"
  waitfor "Завершити" 10 || die "Смужка не повернула на екран дзвінка."
  # 4. Завершити зі сповіщення.
  adb shell input keyevent KEYCODE_HOME; sleep 2
  adb shell cmd statusbar expand-notifications; sleep 2
  ALLOW_AWAY=1
  $UI tap "Завершити" 10 || die "У сповіщенні немає кнопки «Завершити»."
  sleep 2; adb shell cmd statusbar collapse
  audio_normal "вихід на головний екран і завершення зі сповіщення"
  ALLOW_AWAY=
  # 5. Виклик без відповіді: співрозмовник каже «дзвоню», але не відповідає — за 45 с програма кладе слухавку.
  launch_app; sleep 2; open_petro
  echo none > "$PEER/ring-b.go"
  tap "Голосовий виклик"; call_explain_ok
  waitpeer ring-b.ok 60
  waitfor "Дзвонить" 15
  waitfor "Не відповідає" 70 || die "За 45 с дзвінок без відповіді не завершився."
  audio_normal "виклик без відповіді"
  # 6. Миттєве завершення: «Голосовий виклик» і одразу «Завершити».
  home; open_petro
  $UI tap "Голосовий виклик" 10; call_explain_ok
  $UI tap "Завершити" 5 || die "Немає «Завершити»."
  audio_normal "миттєве завершення"
  # 7. «Повернути звук телефона» в «Допомозі».
  home; tap "вкладка 4 з 4"; tap "Допомога"
  tap "Повернути звук телефона"
  waitfor "Готово" 10 || die "«Повернути звук телефона» не сказало «Готово»."
  shot povernuty-zvuk
  $UI tap "Добре" 5 || back
  audio_normal "кнопка «Повернути звук телефона»"
  ok
}

s_call_locked() {
  home
  tap "вкладка 4 з 4"; tap "Приватність"; tap "Замок на вхід"
  tap "Увімкнути замок"
  $UI field 1 || die "Немає поля для коду."
  $UI type "2580"; tap "Зберегти"; sleep 1
  adb shell input keyevent KEYCODE_HOME; sleep 3
  echo go > "$PEER/callme-lock.go"; waitpeer callme-lock.ok 60
  waitfor "Вхідний дзвінок" 40 || die "Вхідний дзвінок не з'явився, коли Ластівка замкнена."
  shot dzvinok-zamknena
  $UI has "Ластівку замкнено" && die "Замість дзвінка з'явився екран замка."
  $UI has "Прийняти" || die "Немає «Прийняти»."
  tap "Відхилити"
  waitpeer hangup-lock.ok 60
  sleep 3
  launch_app; sleep 3
  waitfor "Ластівку замкнено" 15 || die "Після дзвінка чати відкрилися без коду."
  note "після дзвінка програма просить код — чати не відкрилися"
  $UI field 1; $UI type "2580"; tap "Відімкнути"; sleep 2
  tap "вкладка 4 з 4"; tap "Приватність"; tap "Замок на вхід"; tap "Вимкнути замок"
  ok
}

# Зб. 10, 12Б: дочекатися повного запуску телефона, сховати системні вікна помилок, вимкнути перевірку правопису.
prep_phone() {
  local t=0; until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 3; t=$((t + 3)); [ $t -gt 300 ] && break; done
  sleep 20
  adb shell settings put global hide_error_dialogs 1 >/dev/null 2>&1
  adb shell settings put secure spell_checker_enabled 0 >/dev/null 2>&1
  adb shell settings put secure show_ime_with_hard_keyboard 0 >/dev/null 2>&1
  adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard >/dev/null 2>&1
  dismiss_anr
  note "Телефон запущено повністю; системні вікна помилок сховано"
}
export CRASH_LOG="$OUT/padinnia.txt"
prep_phone
adb logcat -c || true
if [ "${MALYI:-0}" = "1" ]; then
  # Малий екран: 480×800 точок, щільність 240 (як старий малий телефон).
  adb shell wm size 480x800; adb shell wm density 240; sleep 2
  note "Екран: $(adb shell wm size | tr -d '\r' | tail -1), $(adb shell wm density | tr -d '\r' | tail -1)"
  run "Встановлення" s_install
  run "Запуск" s_launch s_install
  run "Реєстрація за іменем (малий екран)" s_register s_launch
  run "Пароль: «Пізніше» (малий екран)" s_password_later s_register
  run "Малий екран: до кожної кнопки можна догорнути" s_small s_register
  finish
fi
run "Встановлення" s_install 
run "Запуск" s_launch s_install
run "Реєстрація за іменем" s_register s_launch
run "Пароль: «Пізніше»" s_password_later s_register
run "Вкладки" s_tabs s_register
run "Налаштування: усі розділи" s_settings s_register
run "Збережене" s_saved s_register
run "Запрошення від другого телефона" s_invite s_register
run "Отримати текст і голосове" s_receive s_invite
run "Подвійний дотик до голосового одразу грає (файл навмисно пошкоджений, програма не має впасти)" s_voice_tap s_receive
run "Меню «Додатково» в чаті" s_more s_receive
run "Надіслати текст" s_send s_receive
run "Записати і надіслати голосове" s_voice s_receive
run "Два голосові підряд" s_voice2 s_voice
run "Повідомлення, коли програма закрита" s_closed s_invite
run "Група" s_group s_invite
run "Дзвінки" s_calls s_receive
run "Нові екрани: теми, пошук у чаті, «Про програму», ліцензії" s_new_screens s_group
run "Мелодія для виду сповіщень видна після повернення і перезапуску" s_ringtone s_register
run "Оновлення: стара версія ставить нову, листування лишається" s_update s_saved
run "Стан сповіщень, «Завжди на зв’язку», батарея, пробне сповіщення зі звуком" s_always s_register
run "Вхідний дзвінок у фоні з вимкненим екраном" s_call_bg s_always
run "Вхідний дзвінок у глибокому сні телефона" s_call_doze s_always
run "Кнопки дзвінка після «Вимкнути мікрофон» і скасування під час підготовки" s_call_ui s_receive
run "Дзвінок: гудки, звук після кінця, сповіщення і смужка" s_call_sound s_calls
run "Голосове до кінця і дзвінок, дзвінок і одразу «Завершити», голосове на 1 секунду (без падіння)" s_fg_services s_receive
run "Повідомлення зі звуком після 5 хвилин у фоні з вимкненим екраном" s_bg5 s_always
run "Повідомлення зі звуком після обриву інтернету" s_netdrop s_always
run "Вхідний дзвінок, коли Ластівка замкнена" s_call_locked s_always
run "Повідомлення зі звуком після перезавантаження телефона" s_reboot s_always
echo go > "$PEER/stop.go"
finish
