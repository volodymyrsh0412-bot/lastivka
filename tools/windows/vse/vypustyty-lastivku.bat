@echo off
chcp 65001 >nul
setlocal EnableExtensions EnableDelayedExpansion
title Ластівка: випустити оновлення
rem Бере вже зібрану lastivka-N.apk з цієї папки (найбільший номер) і кладе її в публічний
rem репозиторій lastivka-updates як новий випуск. Телефони з Ластівкою побачать оновлення.
rem Програму не збирає, код не змінює, інших репозиторіїв не чіпає.
rem З параметром avto (так його кличе lastivka-vse.bat після збірки) не чекає на клавішу і не грає звук.
set "AVTO=0"
if /i "%~1"=="avto" set "AVTO=1"
set "HERE=%~dp0"
set "STAN=%HERE%stan"
set "KOD=%HERE%kod"
set "PSH=%HERE%pomichnyk.ps1"
set "LOG=%HERE%stan\zhurnal.txt"
set "WRANGLER_SEND_METRICS=false"
set "PATH=%PATH%;%ProgramFiles%\Git\cmd;%ProgramFiles%\GitHub CLI;%ProgramFiles%\nodejs"

if "%AVTO%"=="0" echo Ластівка: випустити оновлення.
if "%AVTO%"=="0" echo.
if not exist "%STAN%\repo.txt" goto :no_main
set /p REPO=<"%STAN%\repo.txt"
for /f "tokens=1 delims=/" %%o in ("%REPO%") do set "OWNER=%%o"
set "UPD=%OWNER%/lastivka-updates"

rem Найбільший номер серед lastivka-N.apk поруч.
set "N=0"
for %%f in ("%HERE%lastivka-*.apk") do (
  set "NAME=%%~nf"
  set "NUM=!NAME:lastivka-=!"
  set /a TEST=!NUM! 2>nul
  if "!TEST!"=="!NUM!" if !NUM! gtr !N! set "N=!NUM!"
)
if "%N%"=="0" goto :no_apk
echo Випускаю lastivka-%N%.apk.

gh auth status >nul 2>nul
if errorlevel 1 gh auth login --web --git-protocol https
gh auth status >nul 2>nul
if errorlevel 1 goto :gh_failed

gh repo view %UPD% >nul 2>nul
if not errorlevel 1 goto :have_repo
echo Створюю публічний репозиторій lastivka-updates (у ньому лише готова програма і опис оновлення)...
gh repo create %UPD% --public --add-readme --description "Оновлення програми Ластівка: лише готовий APK, номер версії, що нового і SHA-256" >>"%LOG%" 2>&1
if errorlevel 1 goto :repo_failed
:have_repo

gh release view v%N% -R %UPD% >nul 2>nul
if not errorlevel 1 goto :already

set "V=%STAN%\vypusk"
if exist "%V%" rmdir /s /q "%V%"
mkdir "%V%"
copy /y "%HERE%lastivka-%N%.apk" "%V%\lastivka.apk" >nul
set "NOTES=%HERE%shcho-novoho.txt"
if not exist "%NOTES%" set "NOTES=%KOD%\docs\shcho-novoho.txt"
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" relinfo "%V%\lastivka.apk" %N% "%NOTES%" >>"%LOG%" 2>&1
if errorlevel 1 goto :info_failed
if not exist "%NOTES%" (echo Ластівка %N%>"%V%\notes.txt") else copy /y "%NOTES%" "%V%\notes.txt" >nul

echo Кладу випуск на GitHub...
gh release create v%N% "%V%\lastivka.apk" "%V%\version.json" -R %UPD% --title "Ластівка %N%" --notes-file "%V%\notes.txt" --latest >>"%LOG%" 2>&1
if errorlevel 1 goto :release_failed

rem Кнопка «Завантажити» на сторінці запрошення веде на останній випуск (11.6).
if exist "%KOD%\server\node_modules" (
  cd /d "%KOD%\server"
  echo %UPD%| call npx wrangler secret put UPDATES_REPO >>"%LOG%" 2>&1
  cd /d "%HERE%"
)

echo.
if "%AVTO%"=="1" (echo Оновлення %N% випущено: телефони з Ластівкою отримають його самі.& exit /b 0)
echo ГОТОВО: оновлення %N% випущено. Телефони побачать його за кілька годин або одразу
echo після «Перевірити оновлення» в налаштуваннях, розділ «Інструкція, написати нам».
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound ok >nul 2>nul
echo.
pause
exit /b 0

:already
if "%AVTO%"=="1" (echo Оновлення %N% уже випущено раніше.& exit /b 0)
echo Випуск %N% уже є. Спершу зберіть нову програму (lastivka-vse.bat), потім запустіть цей файл.
goto :fail
:no_main
echo Спершу запустіть lastivka-vse.bat і дочекайтеся слова ГОТОВО.
goto :fail
:no_apk
echo Поруч немає файлу lastivka-N.apk. Спершу запустіть lastivka-vse.bat.
goto :fail
:gh_failed
echo Не вдалося увійти в GitHub.
goto :fail
:repo_failed
echo Не вдалося створити репозиторій lastivka-updates. Подробиці в stan\zhurnal.txt.
goto :fail
:info_failed
echo Не вдалося порахувати контрольну суму. Подробиці в stan\zhurnal.txt.
goto :fail
:release_failed
echo Не вдалося покласти випуск на GitHub. Подробиці в stan\zhurnal.txt.
goto :fail
:fail
cd /d "%HERE%"
if "%AVTO%"=="1" exit /b 1
echo.
echo НЕ ВИЙШЛО.
powershell -NoProfile -ExecutionPolicy Bypass -File "%PSH%" sound fail >nul 2>nul
echo.
pause
exit /b 1
