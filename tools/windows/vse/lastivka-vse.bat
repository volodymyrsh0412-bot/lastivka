@echo off
chcp 65001 >nul
setlocal EnableExtensions
title Ластівка: усе одним файлом
rem Робить підряд: програми, репозиторій lastivka на GitHub, ключ підпису в секретах GitHub,
rem сервер lastivka-server на Cloudflare, збірку програми з адресою сервера і завантаження APK.
rem Інших репозиторіїв і серверів не чіпає. Повторний запуск продовжує з місця зупинки і нічого не стирає.
set "HERE=%~dp0"
set "STAN=%HERE%stan"
set "KOD=%HERE%kod"
set "KEYDIR=%HERE%klyuch-pidpysu"
set "PSH=%HERE%pomichnyk.ps1"
set "LOG=%HERE%stan\zhurnal.txt"
set "OUT=%HERE%stan\vyvid.txt"
set "WRANGLER_SEND_METRICS=false"
set "FORCE=0"
if /i "%~1"=="nova-zbirka" set "FORCE=1"
if not exist "%STAN%" mkdir "%STAN%"
echo ==== %date% %time% ====>>"%LOG%"

echo Ластівка: усе одним файлом.
echo Змінюється лише репозиторій lastivka і сервер lastivka-server. Інше не чіпається.
echo Нічого не купується.
echo.
if not exist "%HERE%lastivka.bundle" goto :no_bundle

rem ---------- 1. Програми ----------
echo Крок 1 з 6. Перевіряю git, gh і Node.js...
call :need git Git.Git "%ProgramFiles%\Git\cmd" || goto :fail
call :need gh GitHub.cli "%ProgramFiles%\GitHub CLI" || goto :fail
call :need node OpenJS.NodeJS.LTS "%ProgramFiles%\nodejs" || goto :fail

rem ---------- 2. GitHub ----------
echo Крок 2 з 6. Репозиторій lastivka на GitHub...
gh auth status >nul 2>nul
if errorlevel 1 (
  echo Зараз відкриється браузер. Увійдіть у GitHub і підтвердьте вхід.
  gh auth login --web --git-protocol https
)
gh auth status >nul 2>nul
if errorlevel 1 goto :gh_login_failed
set "OWNER="
for /f "usebackq delims=" %%u in (`gh api user --jq .login`) do set "OWNER=%%u"
if not defined OWNER goto :gh_login_failed
set "REPO=%OWNER%/lastivka"
>"%STAN%\repo.txt" echo %REPO%
set GITID=-c user.name=%OWNER% -c user.email=%OWNER%@users.noreply.github.com -c credential.helper= -c "credential.helper=!gh auth git-credential"

if exist "%KOD%\.git" goto :have_code
git clone --branch main "%HERE%lastivka.bundle" "%KOD%" >>"%LOG%" 2>&1
if errorlevel 1 goto :clone_failed
goto :code_ready
:have_code
rem Новіший архів: код оновлюється лише вперед, нічого не перезаписується.
git -C "%KOD%" fetch "%HERE%lastivka.bundle" main >>"%LOG%" 2>&1
git -C "%KOD%" -c user.name=Lastivka -c user.email=lastivka@localhost merge --no-edit FETCH_HEAD >>"%LOG%" 2>&1
if errorlevel 1 (
  git -C "%KOD%" merge --abort >nul 2>nul
  goto :merge_failed
)
:code_ready
rem Допоміжні файли з нового коду кладемо поруч (TURN для дзвінків, випуск оновлення, кроки Google).
rem Під час повторної збірки з іншого файлу (nova-zbirka) нічого не замінюємо: той файл ще працює.
if "%FORCE%"=="1" goto :helpers_done
for %%f in (turn-klyuchi.bat turn-kroky.txt metered-klyuchi.bat metered-kroky.txt poshta-klyuchi.bat poshta-kroky.txt vypustyty-lastivku.bat google-kroky.txt google-klyuchi.bat PROCHYTAY.txt) do if exist "%KOD%\tools\windows\vse\%%f" copy /y "%KOD%\tools\windows\vse\%%f" "%HERE%%%f" >nul 2>nul
:helpers_done

rem Ключ підпису: створюється один раз на цьому комп'ютері, копія лежить у папці klyuch-pidpysu.
if exist "%KEYDIR%\lastivka-pidpys.p12" goto :have_key
echo Створюю ключ підпису програми...
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" newkey "%KEYDIR%" >>"%LOG%" 2>&1
if not exist "%KEYDIR%\lastivka-pidpys.p12" goto :key_failed
:have_key
set /p CERT=<"%KEYDIR%\vidbytok-sha256.txt"
for /f "usebackq delims=" %%c in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" setcert "%KOD%\server\wrangler.toml" "%CERT%"`) do set "CH=%%c"
if "%CH%"=="changed" git -C "%KOD%" %GITID% commit -q -am "Відбиток ключа підпису для посилань-запрошень" >>"%LOG%" 2>&1

set "NEWREPO=0"
gh repo view %REPO% --json name >nul 2>nul
if not errorlevel 1 goto :repo_exists
set "NEWREPO=1"
echo Створюю публічний репозиторій %REPO%...
gh repo create lastivka --public --description "Ластівка: безкоштовний зашифрований месенджер для Android" >>"%LOG%" 2>&1
if errorlevel 1 goto :repo_failed
:repo_exists
git -C "%KOD%" remote set-url origin https://github.com/%REPO%.git >>"%LOG%" 2>&1

rem ---------- 3. Ключ у секретах GitHub ----------
rem Обов'язково до викладання коду: GitHub читає секрети в мить, коли збірка стає в чергу.
echo Крок 3 з 6. Кладу ключ підпису в секрети GitHub...
gh secret list -R %REPO% >"%OUT%" 2>&1
findstr /c:"LASTIVKA_KEYSTORE_B64" "%OUT%" >nul
if not errorlevel 1 goto :secrets_done
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" b64 "%KEYDIR%\lastivka-pidpys.p12" | gh secret set LASTIVKA_KEYSTORE_B64 -R %REPO% >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" text "%KEYDIR%\parol.txt" | gh secret set LASTIVKA_KEYSTORE_PASS -R %REPO% >>"%LOG%" 2>&1
if errorlevel 1 goto :secret_failed
rem Якщо код уже був на GitHub без ключа, потрібна нова збірка, підписана справжнім ключем.
if "%NEWREPO%"=="0" set "FORCE=1"
:secrets_done
rem Firebase: якщо в папці google вже лежить файл для програми, кладемо його до викладання коду, щоб не збирати двічі.
set "GSERV="
for %%f in ("%HERE%google\google-services*.json") do set "GSERV=%%f"
if not defined GSERV goto :gserv_done
findstr /c:"ua.lastivka.app" "%GSERV%" >nul 2>nul
if errorlevel 1 goto :gserv_wrong
gh secret set LASTIVKA_GOOGLE_SERVICES -R %REPO% < "%GSERV%" >>"%LOG%" 2>&1
if errorlevel 1 goto :gserv_bad
echo Сповіщення Google: файл програми покладено в секрети GitHub.
goto :gserv_done
:gserv_wrong
echo Увага: файл google-services.json не для Ластівки. Збираю без сповіщень Google.
goto :gserv_done
:gserv_bad
echo Увага: не вдалося покласти google-services.json. Збираю без сповіщень Google.
:gserv_done
echo Викладаю код...
call :push || goto :fail

rem ---------- 4. Сервер ----------
echo Крок 4 з 6. Ставлю або оновлюю сервер lastivka-server на Cloudflare...
cd /d "%KOD%\server"
call npm ci --no-audit --no-fund >>"%LOG%" 2>&1
if errorlevel 1 goto :npm_failed
call npx wrangler whoami >"%OUT%" 2>&1
findstr /i /c:"not authenticated" "%OUT%" >nul
if errorlevel 1 goto :cf_logged_in
echo Зараз відкриється браузер. Увійдіть у Cloudflare і натисніть Allow.
call npx wrangler login
if errorlevel 1 goto :cf_login_failed
:cf_logged_in
call npx wrangler deploy >"%OUT%" 2>&1
set "RC=%errorlevel%"
type "%OUT%" >>"%LOG%"
if "%RC%"=="0" goto :deployed
findstr /i /c:"subdomain" "%OUT%" >nul
if errorlevel 1 goto :deploy_failed
echo Cloudflare просить один раз вибрати назву для адреси ваших серверів.
echo Якщо спитає, чи зареєструвати адресу, натисніть y і Enter. Потім напишіть коротку назву англійськими літерами і Enter.
call npx wrangler deploy
call npx wrangler deploy >"%OUT%" 2>&1
if errorlevel 1 goto :deploy_failed
type "%OUT%" >>"%LOG%"
:deployed
set "URL="
for /f "usebackq delims=" %%u in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" url "%OUT%"`) do set "URL=%%u"
if not defined URL goto :no_url
rem Firebase: ключ сервера з папки google. Значення не показується і не пишеться в журнал.
set "FBKEY="
for %%f in ("%HERE%google\*firebase-adminsdk*.json") do set "FBKEY=%%f"
if not defined FBKEY goto :fbkey_done
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" compact "%FBKEY%" | call npx wrangler secret put FCM_SERVICE_ACCOUNT >>"%LOG%" 2>&1
if errorlevel 1 goto :fbkey_bad
echo Сповіщення Google: ключ покладено на сервер.
goto :fbkey_done
:fbkey_bad
echo Увага: не вдалося покласти ключ Firebase на сервер. Решта працює.
:fbkey_done
>"%HERE%adresa-servera.txt" echo %URL%
cd /d "%HERE%"
for /f "usebackq delims=" %%c in (`powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" setaddr "%KOD%\adresa-servera.txt" "%URL%"`) do set "CH=%%c"
if "%CH%"=="changed" git -C "%KOD%" %GITID% commit -q -am "Адреса сервера" >>"%LOG%" 2>&1
if "%CH%"=="changed" call :push || goto :fail
gh variable set LASTIVKA_SERVER -R %REPO% --body "%URL%" >>"%LOG%" 2>&1
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" alive "%URL%" >nul 2>nul
if errorlevel 1 (set "ALIVE=0") else (set "ALIVE=1")

rem ---------- 5. Збірка програми на GitHub ----------
echo Крок 5 з 6. Збираю програму на GitHub. Зазвичай програма готова за 20-30 хвилин.
set "SHA="
for /f "usebackq delims=" %%s in (`git -C "%KOD%" rev-parse HEAD`) do set "SHA=%%s"
if "%FORCE%"=="1" goto :need_build
if exist "%STAN%\gotovo-%SHA%.txt" goto :already_built
:need_build
if exist "%HERE%pomylka-zbirky.txt" del /q "%HERE%pomylka-zbirky.txt" >nul 2>nul
del /q "%HERE%perevirka-telefona-zvit-*.txt" >nul 2>nul
rem Пошук збірки, чекання і завантаження — у pomichnyk.ps1: gh там нічого не питає.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" zbirka "%REPO%" "%SHA%" "%FORCE%" "%HERE%." "%STAN%"
set "ZRC=%errorlevel%"
if "%ZRC%"=="1" goto :no_run
if "%ZRC%"=="2" goto :build_failed
if "%ZRC%"=="3" goto :download_failed
if not "%ZRC%"=="0" goto :build_slow
set /p APK=<"%STAN%\gotovo-%SHA%.txt"
set "EMU="
if exist "%HERE%perevirka-telefona-zvit-*.txt" set "EMU=1"
goto :done

:already_built
set /p APK=<"%STAN%\gotovo-%SHA%.txt"
echo Програма для цієї версії коду вже зібрана: %APK%

:done
rem 11.7: нова програма одразу стає оновленням для телефонів. Хто не хоче, кладе поруч порожній файл bez-vypusku.txt.
set "VYP=0"
if exist "%HERE%bez-vypusku.txt" goto :no_release
if not exist "%HERE%vypustyty-lastivku.bat" goto :no_release
echo.
echo Крок 6 з 6. Випускаю оновлення для телефонів...
call "%HERE%vypustyty-lastivku.bat" avto
if errorlevel 1 (set "VYP=2") else (set "VYP=1")
:no_release
cd /d "%HERE%"
echo.
echo ГОТОВО.
echo Репозиторій: https://github.com/%REPO%
echo Сервер: %URL%
echo Програма: %APK% лежить у цій самій папці.
if defined EMU for %%r in ("%HERE%perevirka-telefona-*.txt") do findstr /c:"RESULT: OK" "%%~r" >nul && echo Перевірка на віртуальному телефоні пройшла: %%~nxr
if defined EMU for %%r in ("%HERE%perevirka-telefona-*.txt") do findstr /c:"RESULT: FAIL" "%%~r" >nul && echo Увага: перевірка на віртуальному телефоні знайшла помилку. Подробиці у %%~nxr
if "%VYP%"=="2" echo Увага: програму зібрано, але оновлення для телефонів не випущено. Поставте APK вручну. Подробиці в stan\zhurnal.txt.
if "%ALIVE%"=="0" echo Увага: сервер поки не відповів. Нова адреса інколи оживає за кілька хвилин.
echo Копія ключа підпису лежить у папці klyuch-pidpysu. Збережіть її: без неї оновлення програми не стануть поверх старої.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound ok >nul 2>nul
start "" explorer "%HERE%"
echo.
pause
exit /b 0

rem ---------- допоміжне ----------
:need
where %1 >nul 2>nul
if not errorlevel 1 exit /b 0
set "PATH=%PATH%;%~3"
where %1 >nul 2>nul
if not errorlevel 1 exit /b 0
where winget >nul 2>nul
if errorlevel 1 (
  echo Немає програми %1, і не вдалося її встановити: на комп'ютері немає winget. Встановіть %1 вручну і запустіть файл ще раз.
  exit /b 1
)
echo Встановлюю %1...
winget install --id %2 -e --silent --accept-package-agreements --accept-source-agreements >>"%LOG%" 2>&1
where %1 >nul 2>nul
if not errorlevel 1 exit /b 0
echo Не вдалося встановити %1. Подробиці в stan\zhurnal.txt. Можна встановити вручну і запустити файл ще раз.
exit /b 1

:push
git -C "%KOD%" %GITID% push origin main >>"%LOG%" 2>&1
if not errorlevel 1 exit /b 0
echo Не вдалося викласти код у %REPO%. Якщо там уже є інший код, його не перезаписано. Подробиці в stan\zhurnal.txt.
exit /b 1

:no_bundle
echo Поруч із цим файлом немає lastivka.bundle. Розпакуйте архів повністю.
goto :fail
:gh_login_failed
echo Не вдалося увійти в GitHub.
goto :fail
:clone_failed
echo Не вдалося розпакувати код з lastivka.bundle. Подробиці в stan\zhurnal.txt.
goto :fail
:merge_failed
echo Не вдалося поєднати новий код зі старим у папці kod. Нічого не перезаписано. Подробиці в stan\zhurnal.txt.
goto :fail
:key_failed
echo Не вдалося створити ключ підпису. Подробиці в stan\zhurnal.txt.
goto :fail
:repo_failed
echo Не вдалося створити репозиторій lastivka. Подробиці в stan\zhurnal.txt.
goto :fail
:secret_failed
echo Не вдалося покласти ключ підпису в секрети GitHub.
goto :fail
:npm_failed
echo Не вдалося завантажити програми для сервера. Перевірте інтернет. Подробиці в stan\zhurnal.txt.
goto :fail
:cf_login_failed
echo Не вдалося увійти в Cloudflare.
goto :fail
:deploy_failed
echo Cloudflare не прийняв сервер. Подробиці в stan\zhurnal.txt.
goto :fail
:no_url
echo Сервер поставлено, але я не знайшов його адресу. Подробиці в stan\zhurnal.txt.
goto :fail
:no_run
echo На GitHub не почалася збірка програми. Відкрийте репозиторій, розділ Actions, і перевірте, чи вони увімкнені.
goto :fail
:build_failed
echo Збірка програми на GitHub не вдалася. Що саме не так, записано у файл pomylka-zbirky.txt.
goto :fail
:build_slow
echo GitHub збирає задовго. Збірка там триває далі. Запустіть цей файл ще раз трохи згодом, він продовжить.
goto :fail
:download_failed
echo Збірка вдалася, але не вдалося завантажити програму. Запустіть файл ще раз.
goto :fail

:fail
cd /d "%HERE%"
echo.
echo НЕ ВИЙШЛО. Те, що вже зроблено, лишається. Запустіть файл ще раз, він продовжить з цього місця.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound fail >nul 2>nul
echo.
pause
exit /b 1
