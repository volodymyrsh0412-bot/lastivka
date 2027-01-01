@echo off
chcp 65001 >nul
setlocal EnableExtensions
title Ластівка: сервер для дзвінків (TURN)
rem Бере ключ Cloudflare TURN з папки turn поруч і кладе його на сервер lastivka-server.
rem Значення ключа не показується на екрані й не пишеться в журнал.
set "HERE=%~dp0"
set "STAN=%HERE%stan"
set "KOD=%HERE%kod"
set "T=%HERE%turn"
set "PSH=%HERE%pomichnyk.ps1"
set "LOG=%HERE%stan\zhurnal.txt"
set "WRANGLER_SEND_METRICS=false"
set "PATH=%PATH%;%ProgramFiles%\Git\cmd;%ProgramFiles%\GitHub CLI;%ProgramFiles%\nodejs"

echo Ластівка: сервер для дзвінків.
echo.
if not exist "%KOD%\server\node_modules" goto :no_main
if not exist "%T%\klyuch-id.txt" goto :no_files
if not exist "%T%\token.txt" goto :no_files

cd /d "%KOD%\server"
echo Кладу на сервер номер ключа TURN...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%T%\klyuch-id.txt" | call npx wrangler secret put CF_TURN_KEY_ID >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo Кладу на сервер ключ TURN...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%T%\token.txt" | call npx wrangler secret put CF_TURN_API_TOKEN >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
if exist "%T%\vlasnyk.txt" (
  echo Кладу на сервер ваше ім'я для попереджень...
  powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%T%\vlasnyk.txt" | call npx wrangler secret put OWNER_HANDLE >>"%LOG%" 2>&1
)
cd /d "%HERE%"

echo.
echo ГОТОВО: сервер для дзвінків налаштовано. Програму перезбирати не потрібно.
echo Файли з папки turn тепер можна видалити.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound ok >nul 2>nul
echo.
pause
exit /b 0

:no_main
echo Спершу запустіть lastivka-vse.bat і дочекайтеся слова ГОТОВО.
goto :fail
:no_files
echo Поруч немає папки turn з файлами klyuch-id.txt і token.txt. Кроки у файлі turn-kroky.txt.
goto :fail
:secret_failed
echo Не вдалося покласти ключ. Подробиці в stan\zhurnal.txt (самого ключа там немає).
goto :fail
:fail
cd /d "%HERE%"
echo.
echo НЕ ВИЙШЛО.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound fail >nul 2>nul
echo.
pause
exit /b 1
