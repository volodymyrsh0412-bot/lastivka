@echo off
chcp 65001 >nul
setlocal
title Ластівка: відкрити репозиторій
rem Цей файл змінює лише репозиторій volodymyrsh0412-bot/lastivka. Інших репозиторіїв не чіпає.
set "REPO=volodymyrsh0412-bot/lastivka"

echo Ластівка: відкрити репозиторій %REPO%
echo.

where gh >nul 2>nul
if errorlevel 1 (
  echo Не знайдено програму gh ^(GitHub CLI^). Встановіть її з cli.github.com і запустіть файл ще раз.
  goto :fail
)

gh auth status >nul 2>nul
if errorlevel 1 (
  echo gh не ввійшов у GitHub. Виконайте "gh auth login" і запустіть файл ще раз.
  goto :fail
)

echo Перевіряю, чи є репозиторій...
gh repo view %REPO% --json name >nul 2>nul
if errorlevel 1 (
  echo Репозиторію lastivka ще немає. Нічого не змінено і нічого не створено.
  goto :fail
)

echo Роблю репозиторій відкритим...
gh repo edit %REPO% --visibility public --accept-visibility-change-consequences
if errorlevel 1 (
  echo Не вийшло змінити репозиторій. Можливо, бракує прав. Нічого не змінено.
  goto :fail
)

for /f "delims=" %%v in ('gh repo view %REPO% --json visibility --jq .visibility') do set "NOW=%%v"
echo.
echo ГОТОВО: репозиторій lastivka тепер відкритий (публічний). Зараз: %NOW%
powershell -NoProfile -Command "[System.Media.SystemSounds]::Asterisk.Play(); Start-Sleep -Milliseconds 900" >nul 2>nul
echo.
pause
exit /b 0

:fail
echo.
echo НЕ ВИЙШЛО.
powershell -NoProfile -Command "[System.Media.SystemSounds]::Hand.Play(); Start-Sleep -Milliseconds 900" >nul 2>nul
echo.
pause
exit /b 1
