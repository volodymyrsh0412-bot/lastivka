@echo off
chcp 65001 >nul
setlocal EnableExtensions
title Ластівка: пошта для кодів входу
rem Кладе на сервер ключ служби пошти, адресу відправника і секрет для відбитків адрес.
rem Значення не показуються на екрані й не пишуться в журнал.
set "HERE=%~dp0"
set "KOD=%HERE%kod"
set "P=%HERE%poshta"
set "PSH=%HERE%pomichnyk.ps1"
set "LOG=%HERE%stan\zhurnal.txt"
set "WRANGLER_SEND_METRICS=false"
set "PATH=%PATH%;%ProgramFiles%\Git\cmd;%ProgramFiles%\GitHub CLI;%ProgramFiles%\nodejs"

echo Ластівка: пошта для кодів входу.
echo.
if not exist "%KOD%\server\node_modules" goto :no_main
if not exist "%P%\klyuch.txt" goto :no_files
if not exist "%P%\vidpravnyk.txt" goto :no_files

cd /d "%KOD%\server"
set "PROV=resend"
if exist "%P%\brevo.txt" set "PROV=brevo"
echo Служба пошти: %PROV%
echo %PROV%| call npx wrangler secret put EMAIL_PROVIDER >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo Кладу на сервер ключ служби пошти...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%P%\klyuch.txt" | call npx wrangler secret put EMAIL_API_KEY >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo Кладу на сервер адресу відправника...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%P%\vidpravnyk.txt" | call npx wrangler secret put EMAIL_FROM >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
rem Секрет для відбитків адрес робиться лише один раз: якщо його змінити, збережені адреси перестануть збігатися.
call npx wrangler secret list > "%TEMP%\lastivka-secrets.txt" 2>>"%LOG%"
findstr /c:"EMAIL_HMAC_SECRET" "%TEMP%\lastivka-secrets.txt" >nul
if errorlevel 1 (
  echo Роблю секрет для відбитків адрес...
  powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" random | call npx wrangler secret put EMAIL_HMAC_SECRET >>"%LOG%" 2>&1
  if errorlevel 1 goto :secret_failed
) else (
  echo Секрет для відбитків адрес уже є, не чіпаю.
)
del "%TEMP%\lastivka-secrets.txt" >nul 2>nul
cd /d "%HERE%"

echo.
echo ГОТОВО: пошта для кодів налаштована. Програму перезбирати не потрібно.
echo Файли з папки poshta тепер можна видалити.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound ok >nul 2>nul
echo.
pause
exit /b 0

:no_main
echo Спершу запустіть lastivka-vse.bat і дочекайтеся слова ГОТОВО.
goto :fail
:no_files
echo Поруч немає папки poshta з файлами klyuch.txt і vidpravnyk.txt. Кроки у файлі poshta-kroky.txt.
goto :fail
:secret_failed
echo Не вдалося покласти значення. Подробиці в stan\zhurnal.txt (самих ключів там немає).
goto :fail
:fail
cd /d "%HERE%"
echo.
echo НЕ ВИЙШЛО.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound fail >nul 2>nul
echo.
pause
exit /b 1
