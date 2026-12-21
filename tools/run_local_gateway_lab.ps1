<#
.SYNOPSIS
  Runs a local Må:rse server, the Windows radio worker and the dashboard on this PC, so a real hybrid
  gateway board on the same LAN can pair to it and be managed from the dashboard (settings, status, terminal).

.DESCRIPTION
  Everything is local and separate from the installed service and from nj01:
    * a fresh data folder (default %TEMP%\maarse-gateway-lab),
    * its own ports (dashboard 8097, gateway 4397, worker 5097, backbone 4297 by default; never 8080 or 4242;
      a busy port is replaced by the next free one),
    * the radio worker built for Windows (tools\meshcore-host\build\meshcore-host.exe, built here when missing:
      needs git, cmake and the Visual Studio Build Tools),
    * a pairing code for the board, printed together with the LAN IP the board must use.
  Everything this script starts is stopped by process id when it ends (Ctrl+C or Q).

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File tools\run_local_gateway_lab.ps1
  powershell -ExecutionPolicy Bypass -File tools\run_local_gateway_lab.ps1 -FakeGateway    # dry run without the board
#>
[CmdletBinding()]
param(
  [string]$DataDir = (Join-Path $env:TEMP "maarse-gateway-lab"),
  [int]$DashboardPort = 8097,
  [int]$GatewayPort = 4397,
  [int]$WorkerPort = 5097,
  [int]$BackbonePort = 4297,
  [string]$LanIp = "",
  [switch]$KeepData,        # keep the data folder from the last run (default: start fresh)
  [switch]$FakeGateway,     # start tools\fake_hybrid_gateway.py instead of waiting for the board
  [switch]$OpenFirewall,    # add a Windows Firewall rule for the gateway port while the lab runs (needs administrator)
  [switch]$SkipBuild,       # do not build anything; use what is there
  [switch]$NoBrowser        # do not open the dashboard in the browser
)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$started = New-Object System.Collections.ArrayList
$firewallRule = $null

function Write-Step($text) { Write-Host "== $text" -ForegroundColor Cyan }

function Find-FreePort([int]$wanted) {
  for ($port = $wanted; $port -lt $wanted + 50; $port++) {
    if ($port -eq 8080 -or $port -eq 4242) { continue }
    try {
      $listener = New-Object System.Net.Sockets.TcpListener([System.Net.IPAddress]::Any, $port)
      $listener.Start(); $listener.Stop()
      return $port
    } catch { }
  }
  throw "No free port near $wanted."
}

function Get-LanIp {
  if ($LanIp) { return $LanIp }
  $route = Get-NetRoute -DestinationPrefix "0.0.0.0/0" -ErrorAction SilentlyContinue | Sort-Object RouteMetric | Select-Object -First 1
  if ($route) {
    $address = Get-NetIPAddress -AddressFamily IPv4 -InterfaceIndex $route.InterfaceIndex -ErrorAction SilentlyContinue |
      Where-Object { $_.IPAddress -notlike "169.254.*" } | Select-Object -First 1
    if ($address) { return $address.IPAddress }
  }
  throw "Could not find this PC's LAN address. Pass it with -LanIp."
}

function Find-VcVars {
  $known = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\2022\BuildTools\VC\Auxiliary\Build\vcvars64.bat"
  if (Test-Path $known) { return $known }
  $vswhere = "${env:ProgramFiles(x86)}\Microsoft Visual Studio\Installer\vswhere.exe"
  if (Test-Path $vswhere) {
    $path = & $vswhere -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath
    if ($path) { return (Join-Path $path "VC\Auxiliary\Build\vcvars64.bat") }
  }
  throw "Visual Studio Build Tools (C++) were not found."
}

function Build-Worker {
  $host_ = Join-Path $root "tools\meshcore-host"
  $exe = Join-Path $host_ "build\meshcore-host.exe"
  if ((Test-Path $exe) -or $SkipBuild) { return $exe }
  Write-Step "Building the Windows radio worker (first run only, a few minutes)"
  $revision = (Get-Content (Join-Path $root "firmware\meshcore-gateway\MESHCORE_REVISION") -Raw).Trim()
  $source = Join-Path $host_ "meshcore-src"
  if (-not (Test-Path (Join-Path $source ".git"))) {
    git init -q $source
    git -C $source fetch -q --depth 1 https://github.com/meshcore-dev/meshcore $revision
    git -C $source checkout -q --detach FETCH_HEAD
  }
  if ((git -C $source rev-parse HEAD).Trim() -ne $revision) { throw "Expected MeshCore revision $revision in $source." }
  $vcvars = Find-VcVars
  $build = Join-Path $host_ "build"
  cmd /c "call `"$vcvars`" >nul && cmake -S `"$host_`" -B `"$build`" -G `"NMake Makefiles`" -DCMAKE_BUILD_TYPE=Release && cmake --build `"$build`""
  if (-not (Test-Path $exe)) { throw "The worker did not build." }
  return $exe
}

function Build-Server {
  $exe = Join-Path $root "target\debug\maarse-server.exe"
  if ($SkipBuild -and (Test-Path $exe)) { return $exe }
  Write-Step "Building maarse-server"
  Push-Location $root
  try { cargo build -p maarse-host --bin maarse-server; if ($LASTEXITCODE -ne 0) { throw "cargo build failed" } } finally { Pop-Location }
  return $exe
}

function Stop-Started {
  foreach ($process in $started) {
    try {
      if (-not $process.HasExited) {
        # the server starts the radio worker as its child: stop the children first
        Get-CimInstance Win32_Process -Filter "ParentProcessId=$($process.Id)" -ErrorAction SilentlyContinue |
          ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
        Stop-Process -Id $process.Id -Force -ErrorAction SilentlyContinue
        Write-Host "Stopped process $($process.Id)"
      }
    } catch { }
  }
  if ($firewallRule) { Remove-NetFirewallRule -DisplayName $firewallRule -ErrorAction SilentlyContinue; Write-Host "Removed the firewall rule" }
}

function New-PairingCode($session, $base) {
  $headers = @{ Origin = $base }
  $answer = Invoke-RestMethod -Uri "$base/api/meshcore/gateway/pairing" -Method Post -WebSession $session -Headers $headers `
    -ContentType "application/json" -Body '{"id":"g1"}'
  return $answer.code
}

try {
  $DashboardPort = Find-FreePort $DashboardPort
  $GatewayPort = Find-FreePort $GatewayPort
  $WorkerPort = Find-FreePort $WorkerPort
  $BackbonePort = Find-FreePort $BackbonePort
  $ip = Get-LanIp

  $workerExe = Build-Worker
  $serverExe = Build-Server

  if ((Test-Path $DataDir) -and -not $KeepData) { Remove-Item -Recurse -Force $DataDir }
  New-Item -ItemType Directory -Force $DataDir | Out-Null
  $password = -join ((48..57) + (65..90) + (97..122) | Get-Random -Count 16 | ForEach-Object { [char]$_ })
  & $serverExe --set-admin-password $password --data $DataDir | Out-Null
  # The pairing code needs the gateway name and port saved the way the dashboard saves them.
  Set-Content -Path (Join-Path $DataDir "meshcore-gateway-host.txt") -Value $ip -Encoding ASCII
  Set-Content -Path (Join-Path $DataDir "settings.txt") -Value "--meshcore-gateway 0.0.0.0:$GatewayPort" -Encoding ASCII

  if ($OpenFirewall) {
    $firewallRule = "Maarse gateway lab $GatewayPort"
    New-NetFirewallRule -DisplayName $firewallRule -Direction Inbound -Protocol TCP -LocalPort $GatewayPort -Action Allow -Profile Private | Out-Null
  }

  Write-Step "Starting the server"
  if (Test-Path $workerExe) { $env:MAARSE_MESHCORE_WORKER = $workerExe }
  $log = Join-Path $DataDir "server.log"
  $server = Start-Process -FilePath $serverExe -PassThru -WindowStyle Hidden -RedirectStandardOutput $log -RedirectStandardError (Join-Path $DataDir "server.err") `
    -ArgumentList @("--data", $DataDir, "--http", "127.0.0.1:$DashboardPort", "--listen", "127.0.0.1:$BackbonePort", "--public-addr", "127.0.0.1:$BackbonePort", "--meshcore-worker", "127.0.0.1:$WorkerPort")
  [void]$started.Add($server)

  $base = "http://127.0.0.1:$DashboardPort"
  $session = $null
  for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Milliseconds 500
    if ($server.HasExited) { throw "The server stopped. See $log and $(Join-Path $DataDir 'server.err')." }
    try {
      $session = New-Object Microsoft.PowerShell.Commands.WebRequestSession
      $null = Invoke-WebRequest -Uri "$base/login" -Method Post -WebSession $session -Body @{ password = $password } -MaximumRedirection 0 -ErrorAction SilentlyContinue
      if ($session.Cookies.GetCookies($base).Count -gt 0) { break }
    } catch { }
  }
  if (-not $session -or $session.Cookies.GetCookies($base).Count -eq 0) { throw "Could not log in to the dashboard." }
  # The first token is made when the Gateways page is first opened; make it now.
  $null = Invoke-RestMethod -Uri "$base/api/meshcore/gateway/token" -Method Post -WebSession $session -Headers @{ Origin = $base } -ContentType "application/json" -Body '{"id":"g1"}'

  if ($FakeGateway) {
    $python = if (Get-Command python -ErrorAction SilentlyContinue) { "python" } else { "py" }
    $fake = Start-Process -FilePath $python -PassThru -WindowStyle Hidden -RedirectStandardOutput (Join-Path $DataDir "fake.log") -RedirectStandardError (Join-Path $DataDir "fake.err") `
      -ArgumentList @((Join-Path $root "tools\fake_hybrid_gateway.py"), "--data", $DataDir, "--id", "g1", "--server", "$($ip):$GatewayPort", "--kiss-only")
    [void]$started.Add($fake)
  }

  $code = New-PairingCode $session $base
  Write-Host ""
  Write-Host "================ Gateway lab is running ================" -ForegroundColor Green
  Write-Host "Dashboard:       $base/#meshcore"
  Write-Host "Admin password:  $password        (user: the dashboard has a single admin login)"
  Write-Host "LAN IP of this PC (the board connects here): $ip   gateway port: $GatewayPort"
  Write-Host "Pairing code (valid 10 minutes, works once):"
  Write-Host "  $code" -ForegroundColor Yellow
  Write-Host "On the board: its setup page > Pairing code, paste the code. The code already contains $($ip):$GatewayPort."
  Write-Host "Data folder:     $DataDir   (server.log inside)"
  Write-Host "Windows Firewall must let TCP $GatewayPort in (run with -OpenFirewall as administrator, or allow it yourself)."
  Write-Host "Keys: P = new pairing code, Q or Ctrl+C = stop everything this script started"
  Write-Host "========================================================="
  if (-not $NoBrowser) { Start-Process $base | Out-Null }

  while ($true) {
    if ($server.HasExited) { Write-Host "The server stopped." -ForegroundColor Red; break }
    $pressed = $false
    try { $pressed = [Console]::KeyAvailable } catch { }
    if ($pressed) {
      $key = [Console]::ReadKey($true).KeyChar.ToString().ToUpper()
      if ($key -eq "Q") { break }
      if ($key -eq "P") { Write-Host "New pairing code: $(New-PairingCode $session $base)" -ForegroundColor Yellow }
    }
    Start-Sleep -Milliseconds 300
  }
} finally {
  Write-Step "Stopping"
  Stop-Started
}
