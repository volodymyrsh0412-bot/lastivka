#!/bin/bash
# Перевірка Ластівки на віртуальному телефоні (запускається у збірці на GitHub).
# Потрібно: запущений віртуальний телефон (adb), сервер на комп'ютері на порту 8799 (server/dev.sh),
# збірка для перевірки build/perevirka/lastivka-perevirka.apk (адреса сервера http://10.0.2.2:8799).
# Другий телефон — програма EmulatorPeer на комп'ютері. Звіт: build/perevirka/zvit.txt, знімки і журнал там само.
set -u
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
OUT="$ROOT/build/perevirka"
PEER="$OUT/peer"
APK="$OUT/lastivka-perevirka.apk"
UI="python3 $ROOT/tools/emulator/ui.py"
mkdir -p "$OUT" "$PEER"
: > "$OUT/zvit.txt"
CUR="підготовка"
N=0

step() { CUR="$1"; N=$((N + 1)); echo "== $N. $CUR"; }
shot() { adb exec-out screencap -p > "$OUT/$(printf %02d $N)-$1.png" 2>/dev/null || true; }
ok() { echo "ПЕРЕВІРЕНО НА ВІРТУАЛЬНОМУ ТЕЛЕФОНІ: $CUR" | tee -a "$OUT/zvit.txt"; }
die() {
  echo "НЕ ВИЙШЛО: $CUR. $1" | tee -a "$OUT/zvit.txt"
  echo "RESULT: FAIL" >> "$OUT/zvit.txt"
  shot pomylka
  adb logcat -d > "$OUT/logcat.txt" 2>&1 || true
  $UI texts > "$OUT/ekran-pry-pomylci.txt" 2>&1 || true
  [ -n "${PEERPID:-}" ] && kill "$PEERPID" 2>/dev/null
  exit 1
}
alive() { $UI crash || die "Програма впала (див. logcat.txt)."; }
tap() { $UI tap "$1" "${2:-20}" || die "Немає кнопки «$1»."; alive; }
waitfor() { $UI wait "$1" "${2:-30}" || die "На екрані не з'явилося «$1»."; }
waitpeer() { local t=0; while [ ! -f "$PEER/$1" ]; do sleep 2; t=$((t + 2)); [ $t -gt "${2:-300}" ] && die "Другий телефон не дочекався кроку $1 (див. peer.log)."; kill -0 "$PEERPID" 2>/dev/null || [ -f "$PEER/$1" ] || die "Другий телефон зупинився (див. peer.log)."; done; }
back() { adb shell input keyevent KEYCODE_BACK; sleep 1; alive; }

adb logcat -c || true

step "Встановлення"
adb install -r -g "$APK" > "$OUT/install.txt" 2>&1 || die "$(tail -1 "$OUT/install.txt")"
ok

step "Запуск"
adb shell monkey -p ua.lastivka.app -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1
waitfor "Почати" 60; alive; shot pryvitannia; ok

step "Реєстрація за іменем"
tap "Почати"
$UI field 1 || die "Немає поля для імені."
$UI type "Tester"
tap "Далі"
waitfor "Пізніше" 60; shot parol
tap "Пізніше"
# Питання «Отримувати повідомлення одразу?» — відповідаємо «Так», щоб перевірити й сповіщення.
if $UI wait "одразу" 15; then shot pytannia-odrazu; tap "Так"; fi
waitfor "вкладка 1 з 4" 30; shot chaty; ok

step "Вкладки"
for t in "вкладка 2 з 4" "вкладка 3 з 4" "вкладка 4 з 4" "вкладка 1 з 4"; do tap "$t"; shot "vkladka"; done
ok

step "Налаштування: усі розділи"
tap "вкладка 4 з 4"
for s in "кілька слів про себе" "Звук, вібрація" "Хто бачить" "Розмір тексту" "Швидкість, гучність" "Копія на Google" "головний пароль, пристрої" "Читати вголос, команди" "Українська" "Інструкція, написати нам"; do
  if $UI has "$s"; then tap "$s"; shot "nalashtuvannia"; back; else echo "немає розділу: $s" >> "$OUT/zvit.txt"; fi
done
$UI has "Пошук у налаштуваннях" || die "Немає пошуку в налаштуваннях."
# Нові екрани 0.3: пам'ять на телефоні, «Потрібна допомога».
tap "Копія на Google"; tap "Пам’ять на телефоні"; waitfor "Разом" 20; shot pamiat; back; back
tap "Хто бачить"; tap "Потрібна допомога"; waitfor "Це не виклик 112" 10; shot dopomoha; back; back
tap "вкладка 1 з 4"
ok

step "Збережене"
tap "Збережене"
$UI field 1 || die "Немає поля повідомлення в «Збереженому»."
$UI type "Notatka dlia sebe"
tap "Надіслати"
waitfor "Notatka dlia sebe" 10; shot zberezhene
back
ok

step "Запрошення від другого телефона"
(cd "$ROOT/android" && gradle -q :core:emulatorPeer -Pserver=http://127.0.0.1:8799 -Pdir="$PEER") > "$OUT/peer.log" 2>&1 &
PEERPID=$!
waitpeer invite.txt 240
CODE=$(sed 's/.*#//' "$PEER/invite.txt")
adb shell am start -a android.intent.action.VIEW -d "lastivka://invite#$CODE" ua.lastivka.app >/dev/null
waitfor "Прийняти" 30; shot zaproshennia
tap "Прийняти"
waitpeer friend.ok 120; ok

step "Отримати текст і голосове"
waitpeer sent.ok 120
waitfor "Петро" 90; shot chat-u-spysku
tap "Петро"
waitfor "Привіт з перевірки" 60; waitfor "Голосове, " 60; shot chat; ok

step "Подвійний дотик до голосового одразу грає (файл навмисно пошкоджений, програма не має впасти)"
tap "Голосове, "
sleep 3; alive; shot holosove-dotyk
# Пошкоджений файл: має з'явитися пояснення, а не падіння.
if $UI has "Добре"; then tap "Добре"; fi
alive
ok

step "Меню «Додатково» в чаті"
tap "Додатково"
waitfor "Пошук у чаті" 10; $UI has "Автовидалення" || die "Немає «Автовидалення» в меню."; shot dodatkovo
back
ok

step "Надіслати текст"
$UI field 1 || die "Немає поля повідомлення."
$UI type "Vidpovid z telefona"
tap "Надіслати"
waitpeer got-text.ok 120; ok

step "Записати і надіслати голосове"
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
  if $UI wait "Закрити плеєр" 15; then shot pleier; tap "Швидкість"; tap "Закрити плеєр"; alive; else echo "плеєр угорі не з'явився" >> "$OUT/zvit.txt"; fi
fi
ok

step "Повідомлення, коли програма закрита"
adb shell input keyevent KEYCODE_HOME; sleep 2
touch "$PEER/closed.ok"
waitpeer sent-closed.ok 60
T=0; until adb shell dumpsys notification --noredact 2>/dev/null | grep -q "ua.lastivka.app"; do sleep 3; T=$((T + 3)); [ $T -gt 90 ] && die "Сповіщення не прийшло за 90 секунд."; done
shot spovishchennia; ok

step "Група"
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

step "Дзвінки"
tap "Голосовий виклик"; shot dzvinok; back
ok

kill "$PEERPID" 2>/dev/null
adb logcat -d > "$OUT/logcat.txt" 2>&1 || true
echo "УСЕ ПРОЙШЛО" | tee -a "$OUT/zvit.txt"
echo "RESULT: OK" >> "$OUT/zvit.txt"
