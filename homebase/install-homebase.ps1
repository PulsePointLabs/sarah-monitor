<#
  Installs (or updates) Sarah home base on this Windows PC. Run from the repo root in PowerShell:

      .\homebase\install-homebase.ps1 -DataDir F:\SarahHome

  What it does, and nothing else:
    1. Builds the server (gradlew :homebase:installDist).
    2. Copies it to <DataDir>\app, and a Java runtime to <DataDir>\runtime (so an Android Studio update can't break it).
    3. Adds a Task Scheduler task "Sarah home base" that starts it hidden when you sign in (restarts it if it stops).
    4. Starts it now, listening on 127.0.0.1:<Port> only.
    5. Asks Tailscale to serve it on your tailnet over HTTPS (tailnet only, nothing else changed).
    6. 0.73: puts ONLY the safety alert pages on the internet (Tailscale Funnel, HTTPS port 10000 to 127.0.0.1:8463).
       That listener answers /a/<random link> and nothing else of the home base; links end 72 hours after an alert.
  Your data in <DataDir> is never touched by an update.
#>
param(
    [string]$DataDir = "$env:USERPROFILE\SarahHome",
    [int]$Port = 8459,
    [string]$Java = "C:\Program Files\Android\Android Studio\jbr",
    [string]$Tailscale = "C:\Program Files\Tailscale\tailscale.exe"
)
$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent $PSScriptRoot
$task = "Sarah home base"

Write-Host "Building..."
$env:JAVA_HOME = $Java
$env:Path = $env:Path.Replace('"', '')
Push-Location $repo
try { & .\gradlew.bat :homebase:installDist -q; if ($LASTEXITCODE -ne 0) { throw "build failed" } } finally { Pop-Location }

Write-Host "Stopping the old one (if running)..."
if (Get-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue) { Stop-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue }
Get-CimInstance Win32_Process -Filter "Name='javaw.exe'" | Where-Object { $_.CommandLine -like "*com.pulsepointlabs.sarahhome.MainKt*" } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force -ErrorAction SilentlyContinue }
Start-Sleep -Seconds 1

New-Item -ItemType Directory -Force $DataDir | Out-Null
$app = Join-Path $DataDir "app"
if (Test-Path $app) { Remove-Item -Recurse -Force $app }
Copy-Item -Recurse (Join-Path $repo "homebase\build\install\sarah-home") $app
$runtime = Join-Path $DataDir "runtime"
if (-not (Test-Path (Join-Path $runtime "bin\javaw.exe"))) {
    Write-Host "Copying a Java runtime to $runtime..."
    Copy-Item -Recurse $Java $runtime
}

$javaw = Join-Path $runtime "bin\javaw.exe"
$cp = (Join-Path $app "lib\*")
$argLine = "-Xmx1g -cp `"$cp`" com.pulsepointlabs.sarahhome.MainKt --data `"$DataDir`" --port $Port"
$action = New-ScheduledTaskAction -Execute $javaw -Argument $argLine -WorkingDirectory $DataDir
$trigger = New-ScheduledTaskTrigger -AtLogOn -User "$env:USERDOMAIN\$env:USERNAME"
$settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable `
    -ExecutionTimeLimit ([TimeSpan]::Zero) -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1) -MultipleInstances IgnoreNew
Register-ScheduledTask -TaskName $task -Action $action -Trigger $trigger -Settings $settings `
    -Description "Sarah home base: keeps Sarah Monitor sessions, Sarah's memory and brain. Listens on 127.0.0.1:$Port only." -Force | Out-Null
Start-ScheduledTask -TaskName $task

Write-Host "Waiting for it to answer..."
$ok = $false
foreach ($i in 1..30) {
    try { $r = Invoke-RestMethod "http://127.0.0.1:$Port/v1/ping" -TimeoutSec 2; if ($r.ok) { $ok = $true; break } } catch { Start-Sleep -Seconds 1 }
}
if (-not $ok) { throw "The home base didn't start. Look at $DataDir\logs\homebase.log" }

Write-Host "Putting it on your tailnet (HTTPS port $Port, tailnet only)..."
& $Tailscale serve --bg --https=$Port "http://127.0.0.1:$Port" | Out-Null
Write-Host "Opening the safety alert pages to the internet (Funnel, HTTPS port 10000, alert links only)..."
& $Tailscale funnel --bg --https=10000 "http://127.0.0.1:8463" | Out-Null
$name = (& $Tailscale status --json | ConvertFrom-Json).Self.DNSName.TrimEnd('.')
Write-Host ""
Write-Host "Sarah home base $($r.version) is running."
Write-Host "  Page:  https://${name}:$Port/"
Write-Host "  Data:  $DataDir"
Write-Host "  Alert pages (public, link only):  https://${name}:10000/a/..."
