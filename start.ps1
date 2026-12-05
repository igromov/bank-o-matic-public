# Запустить всё: Docker Desktop (если не запущен) → сборка образа → postgres + app → браузер.
#   ./start.ps1           собрать из текущего кода и запустить
#   ./start.ps1 -NoBuild  запустить уже собранный образ (быстро)
#   ./start.ps1 -Stop     остановить (данные в томе postgres_data остаются)
param([switch]$NoBuild, [switch]$Stop)
Set-Location $PSScriptRoot

function Test-Docker { docker info *> $null; return $LASTEXITCODE -eq 0 }

if (-not (Test-Docker)) {
    Write-Host 'Запускаю Docker Desktop...'
    Start-Process "$env:ProgramFiles\Docker\Docker\Docker Desktop.exe"
    $deadline = (Get-Date).AddMinutes(3)
    while (-not (Test-Docker)) {
        if ((Get-Date) -gt $deadline) { throw 'Docker Desktop не поднялся за 3 минуты' }
        Start-Sleep 3
    }
}

if ($Stop) { docker compose stop; exit $LASTEXITCODE }

$port = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue |
    Where-Object { (Get-Process -Id $_.OwningProcess).ProcessName -notmatch 'docker|wslrelay|com.docker' }
if ($port) { throw 'Порт 8080 занят (бэкенд из IntelliJ?) — остановите его' }

if ($NoBuild) { docker compose up -d } else { docker compose up -d --build }
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

Write-Host 'Жду, пока поднимется приложение...'
$deadline = (Get-Date).AddMinutes(2)
while ($true) {
    # 127.0.0.1, а не localhost: порт проброшен только на IPv4, а PowerShell сначала пробует ::1
    try { Invoke-WebRequest http://127.0.0.1:8080/actuator/health -UseBasicParsing -TimeoutSec 2 | Out-Null; break }
    catch {
        if ((Get-Date) -gt $deadline) { docker compose logs --tail 50 app; throw 'Приложение не ответило за 2 минуты' }
        Start-Sleep 2
    }
}
Write-Host 'Готово: http://localhost:8080'
Start-Process http://localhost:8080
