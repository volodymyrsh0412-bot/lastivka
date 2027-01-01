# Помічник для lastivka-vse.bat і google-klyuchi.bat. Секрети не виводить на екран:
# значення йдуть лише в канал (|) до gh або wrangler.
param([string]$cmd, [string]$a1, [string]$a2, [string]$a3, [string]$a4, [string]$a5)
$ErrorActionPreference = 'Stop'
switch ($cmd) {
  'newkey' {
    # Новий ключ підпису програми (PKCS12), пароль із 28 випадкових знаків.
    New-Item -ItemType Directory -Force $a1 | Out-Null
    $chars = [char[]]'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789'
    $bytes = New-Object byte[] 28
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $pass = -join ($bytes | ForEach-Object { $chars[$_ % $chars.Length] })
    $cert = New-SelfSignedCertificate -Subject 'CN=Lastivka' -KeyAlgorithm RSA -KeyLength 4096 -HashAlgorithm SHA256 `
      -NotAfter (Get-Date).AddYears(50) -CertStoreLocation 'Cert:\CurrentUser\My' -KeyExportPolicy Exportable -FriendlyName 'lastivka'
    $sec = ConvertTo-SecureString $pass -AsPlainText -Force
    Export-PfxCertificate -Cert $cert -FilePath (Join-Path $a1 'lastivka-pidpys.p12') -Password $sec | Out-Null
    Remove-Item ('Cert:\CurrentUser\My\' + $cert.Thumbprint) -DeleteKey
    [IO.File]::WriteAllText((Join-Path $a1 'parol.txt'), $pass)
    $sha = [Security.Cryptography.SHA256]::Create().ComputeHash($cert.RawData)
    [IO.File]::WriteAllText((Join-Path $a1 'vidbytok-sha256.txt'), (($sha | ForEach-Object { $_.ToString('X2') }) -join ':'))
  }
  'random' {
    # 48 випадкових знаків для секрету сервера; лише в канал, не на екран.
    $bytes = New-Object byte[] 36
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    [Console]::Out.Write([Convert]::ToBase64String($bytes))
  }
  'stamp' { [IO.File]::WriteAllText($a1, [string][DateTime]::UtcNow.Ticks) }
  'since' {
    # Скільки хвилин минуло від позначки (файл з 'stamp').
    $t = [long]([IO.File]::ReadAllText($a1).Trim())
    [Console]::Out.Write([Math]::Round(([DateTime]::UtcNow.Ticks - $t) / 600000000.0))
  }
  'b64' { [Console]::Out.Write([Convert]::ToBase64String([IO.File]::ReadAllBytes($a1))) }
  'text' { [Console]::Out.Write(([IO.File]::ReadAllText($a1)).Trim()) }
  'url' {
    $m = Select-String -Path $a1 -Pattern 'https://lastivka-server\.[a-z0-9-]+\.workers\.dev'
    if ($m) { [Console]::Out.Write($m[0].Matches[0].Value) }
  }
  'gjson' {
    # Файл OAuth-клієнта з Google Cloud: client_id і client_secret.
    $j = [IO.File]::ReadAllText($a1) | ConvertFrom-Json
    $w = if ($j.web) { $j.web } else { $j.installed }
    if ($a2 -eq 'id') { [Console]::Out.Write($w.client_id) } else { [Console]::Out.Write($w.client_secret) }
  }
  'compact' {
    # Ключ службового акаунта Firebase одним рядком (переноси є лише між полями).
    $raw = [IO.File]::ReadAllText($a1)
    $null = $raw | ConvertFrom-Json  # перевірка, що це справжній JSON
    [Console]::Out.Write(($raw -replace "[\r\n]+", ''))
  }
  'setcert' {
    # Відбиток ключа підпису у wrangler.toml (для посилань-запрошень, що відкривають програму).
    $t = [IO.File]::ReadAllText($a1)
    $n = [regex]::Replace($t, '(?m)^APK_CERT_SHA256 = "[0-9A-F:]*"', ('APK_CERT_SHA256 = "' + $a2 + '"'))
    if ($n -ne $t) { [IO.File]::WriteAllText($a1, $n, (New-Object Text.UTF8Encoding $false)); 'changed' } else { 'same' }
  }
  'setaddr' {
    $old = if (Test-Path $a1) { ([IO.File]::ReadAllText($a1)).Trim() } else { '' }
    if ($old -ne $a2) { [IO.File]::WriteAllText($a1, $a2 + "`n", (New-Object Text.UTF8Encoding $false)); 'changed' } else { 'same' }
  }
  'findrun' {
    # Знаходить збірку на GitHub для потрібного коміту. a3=1 — запустити нову збірку.
    $since = [datetime]::UtcNow
    $dispatched = $false
    if ($a3 -eq '1') { gh workflow run build.yml -R $a1 --ref main | Out-Null; $dispatched = $true }
    $deadline = (Get-Date).AddMinutes(4)
    while ((Get-Date) -lt $deadline) {
      $runs = @(gh run list -R $a1 --workflow build.yml --commit $a2 --limit 20 --json databaseId,conclusion,createdAt | ConvertFrom-Json)
      if ($dispatched) { $runs = @($runs | Where-Object { ([datetimeoffset]$_.createdAt).UtcDateTime -gt $since.AddSeconds(-10) }) }
      $ok = $runs | Where-Object { $_.conclusion -ne 'failure' -and $_.conclusion -ne 'cancelled' -and $_.conclusion -ne 'startup_failure' } | Select-Object -First 1
      if ($ok) { [Console]::Out.Write($ok.databaseId); exit 0 }
      if (-not $dispatched -and ($runs.Count -gt 0 -or [datetime]::UtcNow -gt $since.AddSeconds(60))) {
        gh workflow run build.yml -R $a1 --ref main | Out-Null
        $dispatched = $true; $since = [datetime]::UtcNow
      }
      Start-Sleep -Seconds 10
    }
    exit 1
  }
  'zbirka' {
    # Чекає збірку на GitHub і завантажує програму. a1 — репозиторій, a2 — коміт, a3=1 — нова збірка,
    # a4 — куди покласти програму, a5 — папка stan. Номер збірки — лише цифри; gh ніколи нічого не питає.
    # Вихід: 0 — програма є; 1 — збірка не почалася; 2 — збірка не вдалася; 3 — не завантажилося; 4 — задовго.
    $ErrorActionPreference = 'Continue'
    $env:GH_PROMPT_DISABLED = '1'
    $env:GH_NO_UPDATE_NOTIFIER = '1'
    $tick = 20
    if ($env:LASTIVKA_TEST_TICK) { $tick = [int]$env:LASTIVKA_TEST_TICK }
    $err = Join-Path $a5 'gh-pomylky.txt'
    $nl = [string[]]@("`t")
    # Список збірок коміту: номер, стан, результат, час. Поля розділено табуляцією, тому масиви JSON тут не потрібні.
    function Runs {
      $out = @(& gh run list -R $a1 --workflow build.yml --commit $a2 --limit 20 --json 'databaseId,status,conclusion,createdAt' --jq '.[] | [.databaseId, .status, .conclusion, .createdAt] | @tsv' 2>>$err)
      foreach ($l in $out) {
        $f = ([string]$l).Split($nl, [StringSplitOptions]::None)
        if ($f.Count -ge 4 -and $f[0] -match '^[0-9]+$') {
          New-Object PSObject -Property @{ id = $f[0]; status = $f[1]; concl = $f[2]; at = $f[3].Trim() }
        }
      }
    }
    function Say([string]$t) { [Console]::Out.WriteLine($t) }
    $begin = [datetime]::UtcNow
    $id = ''
    $asked = $false
    $since = $begin
    if ($a3 -eq '1') { & gh workflow run build.yml -R $a1 --ref main 2>>$err | Out-Null; $asked = $true }
    while ($id -eq '' -and ([datetime]::UtcNow - $begin).TotalMinutes -lt 6) {
      $runs = @(Runs)
      if ($asked) {
        $inv = [Globalization.CultureInfo]::InvariantCulture
        $runs = @($runs | Where-Object { [datetime]::Parse($_.at, $inv, [Globalization.DateTimeStyles]'AdjustToUniversal,AssumeUniversal') -gt $since.AddSeconds(-30) })
      }
      $good = @($runs | Where-Object { $_.concl -ne 'failure' -and $_.concl -ne 'cancelled' -and $_.concl -ne 'startup_failure' -and $_.concl -ne 'timed_out' })
      if ($good.Count -gt 0) { $id = [string]$good[0].id; break }
      # Жодної збірки за півтори хвилини або всі невдалі: просимо GitHub почати нову (лише один раз).
      if (-not $asked -and ($runs.Count -gt 0 -or ([datetime]::UtcNow - $begin).TotalSeconds -gt 90)) {
        $since = [datetime]::UtcNow
        & gh workflow run build.yml -R $a1 --ref main 2>>$err | Out-Null
        $asked = $true
      }
      Start-Sleep -Seconds ([Math]::Min(10, $tick))
    }
    if ($id -notmatch '^[0-9]+$') { exit 1 }
    [IO.File]::WriteAllText((Join-Path $a5 'nomer-zbirky.txt'), $id)
    Say 'Збірка йде на GitHub. Раз на 5 хвилин я казатиму, скільки минуло.'

    $apk = ''
    $tries = 0
    $lastSaid = [datetime]::UtcNow
    $waitFrom = [datetime]::UtcNow
    $tmp = Join-Path $a5 'apk'
    while ($true) {
      $jobs = @{}
      foreach ($l in @(& gh run view $id -R $a1 --json jobs --jq '.jobs[] | [.name, .status, .conclusion] | @tsv' 2>>$err)) {
        $f = ([string]$l).Split($nl, [StringSplitOptions]::None)
        if ($f.Count -ge 3) { $jobs[$f[0]] = ($f[1] + '/' + $f[2].Trim()) }
      }
      $run = [string](@(& gh run view $id -R $a1 --json 'status,conclusion' --jq '[.status, .conclusion] | @tsv' 2>>$err)[0])
      $done = $run.StartsWith('completed')
      if ($apk -eq '' -and $jobs['build'] -eq 'completed/success') {
        # Програма зібрана: завантажуємо одразу, не чекаючи віртуальних телефонів.
        $num = [string](@(& gh run view $id -R $a1 --json number --jq '.number' 2>>$err)[0])
        if ($num -match '^[0-9]+$') {
          if (Test-Path $tmp) { Remove-Item -Recurse -Force $tmp }
          & gh run download $id -R $a1 -n ('lastivka-' + $num) -D $tmp 2>>$err | Out-Null
          $file = @(Get-ChildItem -Path $tmp -Recurse -Filter 'lastivka-*.apk' -ErrorAction SilentlyContinue | Where-Object { $_.Name -match '^lastivka-[0-9]+\.apk$' })
          if ($file.Count -gt 0) {
            Copy-Item -Force $file[0].FullName (Join-Path $a4 $file[0].Name)
            $apk = $file[0].Name
            [IO.File]::WriteAllText((Join-Path $a5 ('gotovo-' + $a2 + '.txt')), $apk + "`r`n")
            Say ''
            Say ('ПРОГРАМА ГОТОВА: ' + $apk + '. Вона вже в цій папці, її можна ставити на телефон.')
            try { [System.Media.SystemSounds]::Asterisk.Play(); Start-Sleep -Milliseconds 900 } catch { }
            if (-not $done) { Say 'Далі GitHub перевіряє її на віртуальних телефонах. Вікно можна лишити, а можна й закрити: програму це не зіпсує.' }
          }
        }
        if ($apk -eq '') { $tries++; if ($tries -ge 15) { exit 3 } }
      }
      if ($jobs['build'] -match '^completed/' -and $jobs['build'] -ne 'completed/success' -and $done) {
        $log = @(& gh run view $id -R $a1 --log-failed 2>&1 | ForEach-Object { [string]$_ })
        [IO.File]::WriteAllLines((Join-Path $a4 'pomylka-zbirky.txt'), [string[]]$log, (New-Object Text.UTF8Encoding $true))
        exit 2
      }
      if ($done -and $apk -ne '') { break }
      if ($done -and $apk -eq '' -and $jobs.Count -gt 0 -and $jobs['build'] -ne 'completed/success') {
        [IO.File]::WriteAllText((Join-Path $a4 'pomylka-zbirky.txt'), ('Збірка ' + $id + ' закінчилася: ' + $run), (New-Object Text.UTF8Encoding $true))
        exit 2
      }
      $min = [Math]::Floor(([datetime]::UtcNow - $waitFrom).TotalMinutes)
      if (([datetime]::UtcNow - $lastSaid).TotalMinutes -ge 5) {
        $lastSaid = [datetime]::UtcNow
        if ($apk -eq '') { Say ('Збираю програму. Минуло ' + $min + ' хвилин.') } else { Say ('Програма вже є, триває перевірка на віртуальних телефонах. Минуло ' + $min + ' хвилин.') }
      }
      if ($min -ge 180) { if ($apk -ne '') { break }; exit 4 }
      Start-Sleep -Seconds $tick
    }
    # Звіти віртуальних телефонів. Якщо їх немає, програма однаково готова.
    $rep = Join-Path $a5 'zvity'
    if (Test-Path $rep) { Remove-Item -Recurse -Force $rep }
    & gh run download $id -R $a1 -p 'perevirka-*' -D $rep 2>>$err | Out-Null
    foreach ($z in @(Get-ChildItem -Path $rep -Recurse -Filter 'zvit-*.txt' -ErrorAction SilentlyContinue)) {
      Copy-Item -Force $z.FullName (Join-Path $a4 ('perevirka-telefona-' + $z.Name))
    }
    exit 0
  }
  'alive' {
    for ($i = 0; $i -lt 6; $i++) {
      try { $r = Invoke-WebRequest -UseBasicParsing -TimeoutSec 10 ($a1 + '/v1/config'); if ($r.StatusCode -eq 200) { exit 0 } } catch { Start-Sleep -Seconds 10 }
    }
    exit 1
  }
  'relinfo' {
    # Опис випуску для оновлення (розділ 11): номер, розмір, SHA-256 і що нового. Пише version.json поруч з APK.
    $f = Get-Item $a1
    $sha = (Get-FileHash -Algorithm SHA256 $f.FullName).Hash.ToLower()
    $notes = ''
    if ($a3 -and (Test-Path $a3)) { $notes = ([IO.File]::ReadAllText($a3)).Trim() }
    $o = [ordered]@{ version = [int]$a2; name = "$a2"; size = $f.Length; sha256 = $sha; apk = 'lastivka.apk'; notes = $notes }
    $json = $o | ConvertTo-Json -Compress
    [IO.File]::WriteAllText((Join-Path $f.DirectoryName 'version.json'), $json, (New-Object System.Text.UTF8Encoding($false)))
  }
  'sound' {
    if ($a1 -eq 'ok') { [System.Media.SystemSounds]::Asterisk.Play() } else { [System.Media.SystemSounds]::Hand.Play() }
    Start-Sleep -Milliseconds 900
  }
  default { Write-Error "unknown command $cmd"; exit 2 }
}
