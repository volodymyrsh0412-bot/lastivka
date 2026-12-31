@echo off
chcp 65001 >nul
setlocal
title Ластівка: встановити сервер
rem Ставить або оновлює сервер «Ластівки» на вашому акаунті Cloudflare.
rem Створює лише сервер lastivka-server і його сховища. Інших серверів не чіпає.
rem Повторний запуск оновлює сервер і не стирає листування та акаунти.
set "HERE=%~dp0"
set "LOG=%HERE%vstanovlennia-servera.log"
set "OUT=%TEMP%\lastivka-deploy.txt"
set "REPO=volodymyrsh0412-bot/lastivka"
set "WRANGLER_SEND_METRICS=false"

echo Сервер Ластівки: встановлення або оновлення.
echo Буде змінено лише сервер lastivka-server. Інші ваші сервери не зміняться.
echo Нічого не купується: усе працює на безкоштовному тарифі Cloudflare.
echo.

where node >nul 2>nul
if errorlevel 1 goto :no_node

if not exist "%HERE%server\package.json" goto :no_folder
cd /d "%HERE%server"

echo Крок 1 з 4. Завантажую потрібні програми, це може тривати кілька хвилин...
call npm ci --no-audit --no-fund >"%LOG%" 2>&1
if errorlevel 1 goto :npm_failed

echo Крок 2 з 4. Перевіряю вхід у Cloudflare...
call npx wrangler whoami >"%OUT%" 2>&1
type "%OUT%" >>"%LOG%"
findstr /i /c:"not authenticated" "%OUT%" >nul
if errorlevel 1 goto :logged_in
echo Зараз відкриється браузер. Увійдіть у свій акаунт Cloudflare і натисніть Allow.
call npx wrangler login
if errorlevel 1 goto :login_failed
:logged_in

echo Крок 3 з 4. Ставлю сервер...
call npx wrangler deploy >"%OUT%" 2>&1
set "RC=%errorlevel%"
type "%OUT%" >>"%LOG%"
if "%RC%"=="0" goto :deployed
findstr /i /c:"subdomain" "%OUT%" >nul
if errorlevel 1 goto :deploy_failed
echo.
echo Cloudflare просить один раз вибрати назву для адреси ваших серверів.
echo Якщо спитає, чи зареєструвати адресу, натисніть y і Enter.
echo Потім напишіть коротку назву англійськими літерами, наприклад volodymyr-servers, і натисніть Enter.
call npx wrangler deploy
if errorlevel 1 goto :deploy_failed
call npx wrangler deploy >"%OUT%" 2>&1
if errorlevel 1 goto :deploy_failed
type "%OUT%" >>"%LOG%"
:deployed

set "URL="
for /f "usebackq delims=" %%u in (`powershell -NoProfile -Command "$m = (Select-String -Path $env:OUT -Pattern 'https://lastivka-server\.[a-z0-9-]+\.workers\.dev').Matches; if ($m) { $m[0].Value }"`) do set "URL=%%u"
if not defined URL goto :no_url
>"%HERE%adresa-servera.txt" echo %URL%

echo Крок 4 з 4. Перевіряю, чи сервер відповідає...
powershell -NoProfile -Command "for ($i = 0; $i -lt 6; $i++) { try { $r = Invoke-WebRequest -UseBasicParsing -TimeoutSec 10 ($env:URL + '/v1/config'); if ($r.StatusCode -eq 200) { exit 0 } } catch { Start-Sleep -Seconds 10 } }; exit 1" >nul 2>nul
if errorlevel 1 (set "ALIVE=0") else (set "ALIVE=1")

set "GH=0"
where gh >nul 2>nul
if errorlevel 1 goto :gh_done
gh auth status >nul 2>nul
if errorlevel 1 goto :gh_done
gh repo view %REPO% --json name >nul 2>nul
if errorlevel 1 goto :gh_done
gh variable set LASTIVKA_SERVER --repo %REPO% --body "%URL%" >>"%LOG%" 2>&1
if errorlevel 1 goto :gh_done
gh workflow run build.yml --repo %REPO% >>"%LOG%" 2>&1
if errorlevel 1 goto :gh_done
set "GH=1"
:gh_done

echo.
echo ГОТОВО: сервер Ластівки працює.
echo Адреса сервера: %URL%
echo Адресу також записано у файл adresa-servera.txt поруч із цим файлом.
if "%ALIVE%"=="0" echo Увага: сервер поки не відповів. Нова адреса інколи оживає за кілька хвилин.
if "%GH%"=="1" echo На GitHub почалася збірка програми з цією адресою сервера.
if "%GH%"=="0" echo GitHub: репозиторію lastivka ще немає або gh не ввійшов, тому збірку не запущено. Адресу збережено у файлі.
powershell -NoProfile -Command "[System.Media.SystemSounds]::Asterisk.Play(); Start-Sleep -Milliseconds 900" >nul 2>nul
echo.
pause
exit /b 0

:no_node
echo Не знайдено Node.js. Встановіть Node.js LTS з сайту nodejs.org і запустіть цей файл ще раз.
goto :fail
:no_folder
echo Поруч із цим файлом немає папки server. Розпакуйте архів повністю і запустіть файл ще раз.
goto :fail
:npm_failed
echo Не вдалося завантажити програми. Перевірте інтернет. Подробиці у файлі vstanovlennia-servera.log.
goto :fail
:login_failed
echo Не вдалося увійти в Cloudflare. Запустіть файл ще раз.
goto :fail
:deploy_failed
echo Cloudflare не прийняв сервер. Подробиці у файлі vstanovlennia-servera.log.
goto :fail
:no_url
echo Сервер поставлено, але я не знайшов його адресу. Подробиці у файлі vstanovlennia-servera.log.
goto :fail

:fail
echo.
echo НЕ ВИЙШЛО. Нічого іншого не змінено.
powershell -NoProfile -Command "[System.Media.SystemSounds]::Hand.Play(); Start-Sleep -Milliseconds 900" >nul 2>nul
echo.
pause
exit /b 1
