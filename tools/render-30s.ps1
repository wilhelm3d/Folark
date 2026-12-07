param(
  [int]$Start = 0,
  [int]$End = 899,
  [int]$Every = 1,
  [int]$Port = 9231,
  [string]$Out = "$PSScriptRoot\..\video\frames30",
  [string]$Page = "$PSScriptRoot\..\video\folark-30s.html"
)
# Renders frames of video/folark-30s.html (30 fps, 1080x1920) with one headless Edge per worker:
# the page loads once, then each frame is window.freezeAt(ms) + a screenshot.
$ErrorActionPreference = "Stop"
$edge = "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe"
$prof = Join-Path $env:TEMP ("folark-cdp-" + $Port)
New-Item -ItemType Directory -Force -Path $Out | Out-Null
$url = "file:///" + ((Resolve-Path $Page).Path -replace '\\','/') + "?shot=0"

$proc = Start-Process -FilePath $edge -PassThru -ArgumentList @(
  "--headless=new","--disable-gpu","--hide-scrollbars","--no-sandbox","--no-first-run",
  "--no-default-browser-check","--disable-sync","--disable-extensions","--allow-file-access-from-files",
  "--remote-debugging-port=$Port","--user-data-dir=$prof",
  "--force-device-scale-factor=1","--window-size=1080,1920","about:blank")
$ready = $false
for ($k = 0; $k -lt 60; $k++) {
  Start-Sleep -Milliseconds 250
  try { $null = Invoke-RestMethod "http://127.0.0.1:$Port/json/version" -TimeoutSec 2; $ready = $true; break } catch {}
}
if (-not $ready) { Write-Output "EDGE-NOT-READY"; exit 1 }
$target = $null
for ($k = 0; $k -lt 40 -and -not $target; $k++) {
  $target = (Invoke-RestMethod "http://127.0.0.1:$Port/json") | Where-Object { $_.type -eq "page" -and $_.url -eq "about:blank" } | Select-Object -First 1
  if (-not $target) { Start-Sleep -Milliseconds 250 }
}
if (-not $target) { Write-Output "NO-PAGE"; Stop-Process -Id $proc.Id -Force; exit 1 }
$ws = New-Object System.Net.WebSockets.ClientWebSocket
$ws.ConnectAsync([Uri]$target.webSocketDebuggerUrl, [Threading.CancellationToken]::None).Wait(10000) | Out-Null

$script:id = 0
function Call([string]$method, [string]$params = "{}") {
  $script:id++
  $json = '{"id":' + $script:id + ',"method":"' + $method + '","params":' + $params + '}'
  $bytes = [Text.Encoding]::UTF8.GetBytes($json)
  $ws.SendAsync((New-Object "System.ArraySegment[byte]" -ArgumentList @(,$bytes)), [Net.WebSockets.WebSocketMessageType]::Text, $true, [Threading.CancellationToken]::None).Wait()
  $buf = New-Object byte[] 16777216
  while ($true) {
    $sb = New-Object Text.StringBuilder
    do {
      $r = $ws.ReceiveAsync((New-Object "System.ArraySegment[byte]" -ArgumentList @(,$buf)), [Threading.CancellationToken]::None).Result
      [void]$sb.Append([Text.Encoding]::UTF8.GetString($buf, 0, $r.Count))
    } while (-not $r.EndOfMessage)
    $msg = $sb.ToString()
    if ($msg -match ('^\{"id":' + $script:id + ',')) { return $msg }
  }
}

[void](Call "Emulation.setDeviceMetricsOverride" '{"width":1080,"height":1920,"deviceScaleFactor":1,"mobile":false}')
[void](Call "Page.navigate" ('{"url":"' + $url + '"}'))
Start-Sleep -Milliseconds 1500

$made = 0
for ($i = $Start; $i -le $End; $i += $Every) {
  $ms = [int][math]::Floor(($i * 1000.0 + 15) / 30)
  [void](Call "Runtime.evaluate" ('{"expression":"window.freezeAt(' + $ms + '); new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r)))","awaitPromise":true}'))
  $resp = Call "Page.captureScreenshot" '{"format":"png","clip":{"x":0,"y":0,"width":1080,"height":1920,"scale":1}}'
  $m = [regex]::Match($resp, '"data":"([^"]+)"')
  if (-not $m.Success) { Write-Output ("NODATA " + $i); continue }
  [IO.File]::WriteAllBytes((Join-Path $Out ("f-{0:d4}.png" -f $i)), [Convert]::FromBase64String($m.Groups[1].Value))
  $made++
}
try { $ws.CloseAsync([Net.WebSockets.WebSocketCloseStatus]::NormalClosure, "done", [Threading.CancellationToken]::None).Wait(2000) | Out-Null } catch {}
Stop-Process -Id $proc.Id -Force -ErrorAction SilentlyContinue
Write-Output ("made=" + $made)
