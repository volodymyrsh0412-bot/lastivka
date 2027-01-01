@echo off
chcp 65001 >nul
setlocal EnableExtensions
title Ластівка: запасний посередник для дзвінків (Metered)
rem Бере назву застосунку і ключ Metered з папки metered поруч і кладе його на сервер lastivka-server.
rem Значення ключа не показується на екрані й не пишеться в журнал.
set "HERE=%~dp0"
set "STAN=%HERE%stan"
set "KOD=%HERE%kod"
set "T=%HERE%metered"
set "PSH=%HERE%pomichnyk.ps1"
set "LOG=%HERE%stan\zhurnal.txt"
set "WRANGLER_SEND_METRICS=false"
set "PATH=%PATH%;%ProgramFiles%\Git\cmd;%ProgramFiles%\GitHub CLI;%ProgramFiles%\nodejs"

echo Ластівка: запасний посередник для дзвінків (Metered).
echo.
if not exist "%KOD%\server\node_modules" goto :no_main
if not exist "%T%\nazva.txt" goto :no_files
if not exist "%T%\klyuch.txt" goto :no_files

cd /d "%KOD%\server"
echo Кладу на сервер назву застосунку Metered...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%T%\nazva.txt" | call npx wrangler secret put METERED_APP >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo Кладу на сервер ключ Metered...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%T%\klyuch.txt" | call npx wrangler secret put METERED_API_KEY >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
if exist "%T%\vlasnyk.txt" (
  echo Кладу на сервер ваше ім'я для попереджень...
  powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%T%\vlasnyk.txt" | call npx wrangler secret put OWNER_HANDLE >>"%LOG%" 2>&1
)
cd /d "%HERE%"

echo.
echo ГОТОВО: запасний посередник для дзвінків налаштовано. Програму перезбирати не потрібно.
echo Файли з папки metered тепер можна видалити.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound ok >nul 2>nul
echo.
pause
exit /b 0

:no_main
echo Спершу запустіть lastivka-vse.bat і дочекайтеся слова ГОТОВО.
goto :fail
:no_files
echo Поруч немає папки metered з файлами nazva.txt і klyuch.txt. Кроки у файлі metered-kroky.txt.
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
