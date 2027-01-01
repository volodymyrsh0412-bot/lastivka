@echo off
chcp 65001 >nul
setlocal EnableExtensions
title Ластівка: ключі Google
rem Бере ключі Google з папки google поруч і кладе їх на сервер і в секрети GitHub.
rem Значення ключів не показуються на екрані й не пишуться в журнал.
set "HERE=%~dp0"
set "STAN=%HERE%stan"
set "KOD=%HERE%kod"
set "G=%HERE%google"
set "PSH=%HERE%pomichnyk.ps1"
set "LOG=%HERE%stan\zhurnal.txt"
set "WRANGLER_SEND_METRICS=false"
set "PATH=%PATH%;%ProgramFiles%\Git\cmd;%ProgramFiles%\GitHub CLI;%ProgramFiles%\nodejs"

echo Ластівка: ключі Google.
echo.
if not exist "%KOD%\server\node_modules" goto :no_main
if not exist "%STAN%\repo.txt" goto :no_main
set /p REPO=<"%STAN%\repo.txt"
if not exist "%G%" goto :no_folder

set "DONE=0"
set "CLIENT="
for %%f in ("%G%\client_secret*.json") do set "CLIENT=%%f"
set "FIREBASE="
for %%f in ("%G%\*firebase-adminsdk*.json") do set "FIREBASE=%%f"
rem Зб. 11: файл програми для Firebase. Після завантаження він може називатися google-services (1).json.
set "GSERV="
for %%f in ("%G%\google-services*.json") do set "GSERV=%%f"

cd /d "%KOD%\server"
if not defined CLIENT goto :skip_client
echo Кладу на сервер вхід через Google...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" gjson "%CLIENT%" id | call npx wrangler secret put GOOGLE_CLIENT_ID >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" gjson "%CLIENT%" secret | call npx wrangler secret put GOOGLE_CLIENT_SECRET >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo   Вхід через Google і копії на Диск: ключ на сервері.
set "DONE=1"
:skip_client

if not defined FIREBASE goto :skip_firebase
echo Кладу на сервер ключ Firebase...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" compact "%FIREBASE%" | call npx wrangler secret put FCM_SERVICE_ACCOUNT >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo   Firebase: ключ на сервері.
set "DONE=1"
:skip_firebase

cd /d "%HERE%"
set "REBUILD=0"
if not exist "%G%\api-klyuch.txt" goto :skip_api
echo Кладу ключ API Google Диска в секрети GitHub...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%G%\api-klyuch.txt" | gh secret set LASTIVKA_GOOGLE_API_KEY -R %REPO% >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo   Ключ API Диска: у секретах GitHub.
set "DONE=1"
set "REBUILD=1"
:skip_api

if not defined GSERV goto :skip_gserv
findstr /c:"\"ua.lastivka.app\"" "%GSERV%" >nul 2>nul
if errorlevel 1 goto :gserv_wrong
echo Кладу файл google-services.json у налаштування збірки GitHub...
gh secret set LASTIVKA_GOOGLE_SERVICES -R %REPO% < "%GSERV%" >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
echo   Firebase для програми: у налаштуваннях збірки GitHub.
set "DONE=1"
set "REBUILD=1"
:skip_gserv

if defined FIREBASE if not defined GSERV echo Увага: ключ Firebase для сервера є, а файлу google-services.json немає. Сповіщення через Google запрацюють, коли покладете і його ^(google-kroky.txt, частина 5^).
if defined GSERV if not defined FIREBASE echo Увага: файл google-services.json є, а ключа з firebase-adminsdk у назві немає. Без нього сервер не зможе слати сигнали ^(google-kroky.txt, частина 5^).

if "%DONE%"=="0" goto :nothing
if "%REBUILD%"=="0" goto :ok
echo.
echo Ключ API Диска і файл Firebase потрібні самій програмі, тому збираю її ще раз.
call "%HERE%lastivka-vse.bat" nova-zbirka
exit /b %errorlevel%

:ok
echo.
echo ГОТОВО: ключі Google покладено на сервер.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound ok >nul 2>nul
echo.
pause
exit /b 0

:no_main
echo Спершу запустіть lastivka-vse.bat і дочекайтеся слова ГОТОВО.
goto :fail
:no_folder
echo Поруч із цим файлом немає папки google. Створіть її і покладіть туди файли, як написано в google-kroky.txt.
goto :fail
:nothing
echo У папці google немає потрібних файлів: client_secret...json, файлу з firebase-adminsdk у назві, google-services.json або api-klyuch.txt.
goto :fail
:gserv_wrong
echo Файл google-services.json не для Ластівки: у ньому немає програми ua.lastivka.app. У Firebase додайте програму Android з назвою ua.lastivka.app і завантажте файл ще раз ^(google-kroky.txt, частина 5^).
goto :fail
:secret_failed
echo Не вдалося покласти ключ. Подробиці в stan\zhurnal.txt (самих ключів там немає).
goto :fail
:fail
cd /d "%HERE%"
echo.
echo НЕ ВИЙШЛО.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound fail >nul 2>nul
echo.
pause
exit /b 1
