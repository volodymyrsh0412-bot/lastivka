# Помічник для lastivka-vse.bat і google-klyuchi.bat. Секрети не виводить на екран:
# значення йдуть лише в канал (|) до gh або wrangler.
param([string]$cmd, [string]$a1, [string]$a2, [string]$a3)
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
