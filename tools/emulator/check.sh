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
alive() { $UI crash || die "Програма впала (див. logcat.txt і рядки вище)."; }
tap() { $UI tap "$1" "${2:-20}"; local r=$?; [ $r -eq 3 ] && die "Програма впала, коли шукали «$1»."; [ $r -ne 0 ] && die "Немає кнопки «$1» (гортали екран)."; alive; }
waitfor() { $UI wait "$1" "${2:-30}"; local r=$?; [ $r -eq 3 ] && die "Програма впала, поки чекали «$1»."; [ $r -ne 0 ] && die "На екрані не з'явилося «$1» (гортали екран)."; alive; }
peerpid() { cat "$OUT/.peerpid" 2>/dev/null; }
waitpeer() { local t=0; while [ ! -f "$PEER/$1" ]; do sleep 2; t=$((t + 2)); [ $t -gt "${2:-300}" ] && die "Другий телефон не дочекався кроку $1 (див. peer.log)."; kill -0 "$(peerpid)" 2>/dev/null || [ -f "$PEER/$1" ] || die "Другий телефон зупинився (див. peer.log)."; done; }
back() { adb shell input keyevent KEYCODE_BACK; sleep 1; alive; }
# Повернутися до списку чатів після невдалого кроку, щоб наступні кроки почалися з відомого місця.
home() {
  adb shell monkey -p ua.lastivka.app -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3
  for _ in 1 2 3 4 5 6; do $UI has "вкладка 1 з 4" >/dev/null 2>&1 && break; adb shell input keyevent KEYCODE_BACK; sleep 1; done
  $UI tap "вкладка 1 з 4" 5 >/dev/null 2>&1 || true
}
# run "Назва" функція [залежить-від ...]: виконує крок у підоболонці; невдачу позначає і йде далі.
run() {
  local name="$1" fn="$2"; shift 2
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
  if [ "$FAILS" -eq 0 ]; then echo "УСЕ ПРОЙШЛО" | tee -a "$OUT/zvit.txt"; echo "RESULT: OK" >> "$OUT/zvit.txt"
  else echo "НЕ ВИЙШЛО КРОКІВ: $FAILS (подробиці вище)" | tee -a "$OUT/zvit.txt"; echo "RESULT: FAIL" >> "$OUT/zvit.txt"; fi
  exit 0
}

s_install() {
  adb install -r -g "$APK" > "$OUT/install.txt" 2>&1 || die "$(tail -1 "$OUT/install.txt")"
  ok
}

s_launch() {
  adb shell monkey -p ua.lastivka.app -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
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
    if $UI has "$s"; then tap "$s"; shot "nalashtuvannia"; back; else note "немає розділу: $s"; fi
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
  $UI type "Notatka dlia sebe"
  tap "Надіслати"
  waitfor "Notatka dlia sebe" 10; shot zberezhene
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
  $UI type "Vidpovid z telefona"
  tap "Надіслати"
  waitpeer got-text.ok 120; ok
}

s_voice() {
  open_petro
  tap "Голосове повідомлення"
  waitfor "Запис" 10
  sleep 3
  tap "Надіслати голосове" 10
  # Прослухати перед надсиланням (частина Б2).
  waitfor "Прослухати" 15; shot proslukhaty
  tap "Прослухати"; sleep 2; alive
  tap "Надіслати" 10
  waitpeer got-voice.ok 120; shot holosove
  # Своє голосове: подвійний дотик грає, угорі з'являється плеєр; «Закрити плеєр» його ховає.
  if $UI has "Ви, Голосове"; then tap "Ви, Голосове"; sleep 2; alive
    if $UI wait "Закрити плеєр" 15; then shot pleier; tap "Швидкість"; tap "Закрити плеєр"; alive; else note "плеєр угорі не з'явився"; fi
  fi
  ok
}

s_closed() {
  adb shell input keyevent KEYCODE_HOME; sleep 2
  touch "$PEER/closed.ok"
  waitpeer sent-closed.ok 60
  T=0; until adb shell dumpsys notification --noredact 2>/dev/null | grep -q "ua.lastivka.app"; do sleep 3; T=$((T + 3)); [ $T -gt 90 ] && die "Сповіщення не прийшло за 90 секунд."; done
  shot spovishchennia; ok
}

s_group() {
  adb shell monkey -p ua.lastivka.app -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3; alive
  while $UI has "Назад"; do back; done
  touch "$PEER/reopened.ok"
  waitpeer group.ok 120
  waitfor "Перевірна група" 90
  tap "Перевірна група"
  waitfor "Всім привіт у групі" 60; shot hrupa
  $UI field 1 || die "Немає поля повідомлення в групі."
  $UI type "U grupi vse dobre"
  tap "Надіслати"
  waitpeer got-group.ok 120
  tap "Додатково"; waitfor "Теми" 10; shot hrupa-dodatkovo; back
  ok
}

s_calls() {
  open_petro
  # Вихідний: екран дзвінка, другий телефон відхиляє.
  tap "Голосовий виклик"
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
  waitfor "Notatka dlia sebe" 20 || die "Після оновлення зникло повідомлення в «Збереженому»."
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
run "Повідомлення, коли програма закрита" s_closed s_invite
run "Група" s_group s_invite
run "Дзвінки" s_calls s_receive
run "Нові екрани: теми, пошук у чаті, «Про програму», ліцензії" s_new_screens s_group
run "Мелодія для виду сповіщень видна після повернення і перезапуску" s_ringtone s_register
run "Оновлення: стара версія ставить нову, листування лишається" s_update s_saved
finish
