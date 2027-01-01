#!/bin/bash
# Зб. 11: чи отримує програма адресу для сигналів від Google (Firebase) на віртуальному телефоні з сервісами Google.
# Перевіряє лише це. Справжній сигнал на повідомлення чи дзвінок тут не перевіряється: для нього потрібен акаунт
# на справжньому сервері й другий телефон. Самої адреси й ключів у звіті немає — лише «вийшло» чи «ні» і причина.
set -u
OUT=build/google/zvit-google.txt
mkdir -p build/google
APK=$(ls build/google/lastivka-*.apk 2>/dev/null | head -1)
{
  echo "Перевірка Firebase: $(date -u '+%Y-%m-%d %H:%M') UTC"
  if [ -z "$APK" ]; then echo "НЕ ВИЙШЛО: немає APK."; exit 0; fi
  adb wait-for-device
  for i in $(seq 1 60); do [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break; sleep 2; done
  if ! adb shell pm path com.google.android.gms >/dev/null 2>&1; then echo "НЕ ВИЙШЛО: на віртуальному телефоні немає сервісів Google."; exit 0; fi
  adb install -r -g "$APK" >/dev/null 2>&1 || { echo "НЕ ВИЙШЛО: програма не встановилася."; exit 0; }
  adb logcat -c
  adb shell am start -n ua.lastivka.app/.MainActivity >/dev/null 2>&1
  RES=""
  for i in $(seq 1 60); do
    RES=$(adb logcat -d -s LastivkaPush:* | grep -oE "LastivkaPush: (ok|error.*)" | tail -1)
    [ -n "$RES" ] && break
    sleep 3
  done
  case "$RES" in
    *": ok") echo "ВИЙШЛО: програма отримала в Google адресу для сигналів." ;;
    *error*) echo "НЕ ВИЙШЛО: ${RES#LastivkaPush: }" ;;
    *) echo "НЕ ВИЙШЛО: за 3 хвилини програма не отримала відповіді від Google." ;;
  esac
  echo "Не перевірялося тут: справжній сигнал на нове повідомлення й дзвінок на заблокованому екрані (потрібен справжній сервер, акаунт і другий телефон)."
} > "$OUT" 2>&1
cat "$OUT"
