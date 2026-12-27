param(
    [ValidateSet('Start','Stop','Verify')]
    [string]$Action = 'Start',
    [switch]$NoBrowser
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
$root = Split-Path $PSScriptRoot
Set-Location -LiteralPath $root
$windows = $env:OS -eq 'Windows_NT'
$work = (New-Item -ItemType Directory -Force -Path '.work/native').FullName
$ready = Join-Path $work 'ready.json'
$pidFile = Join-Path $work 'supervisor.pid'
$stopFile = Join-Path $work 'stop'
$supervisor = $null
if (Test-Path -LiteralPath $pidFile) {
    $supervisor = Get-Process -Id ([int](Get-Content -LiteralPath $pidFile -Raw)) -ErrorAction SilentlyContinue
    if ($supervisor -and $supervisor.ProcessName -ne 'node') { $supervisor = $null }
}
if ($Action -eq 'Stop') {
    if ($supervisor) {
        New-Item -ItemType File -Path $stopFile -Force | Out-Null
        if (!$supervisor.WaitForExit(60000)) { throw '等待服务停止超时，请检查 .work/native/service.log。' }
    }
    Write-Host '本机版已停止，保留数据库。'
    exit 0
}
if (!$supervisor) {
    if ($Action -eq 'Verify') { throw '本机版尚未启动。' }
    if ($windows) {
        . "$PSScriptRoot/windows-tools.ps1"
        Set-WindowsTools
    }
    foreach ($file in 'campus_bike.sql','web/package-lock.json','backend/pom.xml','deploy/verify.ps1') {
        if (!(Test-Path -LiteralPath $file)) { throw "缺少项目文件 $file" }
    }
    foreach ($name in 'java','javac','node','mysqld','mysql','mysqladmin') {
        Get-Command $name -CommandType Application | Out-Null
    }
    Push-Location backend
    if ($windows) { & .\mvnw.cmd -B -ntp package } else { & ./mvnw -B -ntp package }
    if ($LASTEXITCODE) { throw '后端构建失败。' }
    Pop-Location
    Push-Location web
    $npm = if ($windows) { 'npm.cmd' } else { 'npm' }
    & $npm ci --no-audit --no-fund
    if ($LASTEXITCODE) { throw '前端依赖安装失败。' }
    & $npm run build
    if ($LASTEXITCODE) { throw '前端构建失败。' }
    Pop-Location
    foreach ($file in $ready,$stopFile) {
        if (Test-Path -LiteralPath $file) { Remove-Item -LiteralPath $file }
    }
    & node deploy/launch.mjs
    if ($LASTEXITCODE) { throw '启动本机服务失败。' }
    $supervisor = Get-Process -Id ([int](Get-Content -LiteralPath $pidFile -Raw))
}
$deadline = (Get-Date).AddMinutes(5)
while (!(Test-Path -LiteralPath $ready)) {
    if ($supervisor.HasExited -or (Get-Date) -gt $deadline) {
        throw "服务启动失败或超时，请查看 $work/service.log 和 $work/mysql.log。"
    }
    Start-Sleep -Milliseconds 500
}
$status = Get-Content -LiteralPath $ready -Raw | ConvertFrom-Json
if ($status.pid -ne $supervisor.Id) { throw '运行状态与本机服务进程不一致。' }
$url = "http://127.0.0.1:$([int]$status.port)"
& "$PSScriptRoot/verify.ps1" $url
Write-Host "访问地址 $url    账号 admin    密码 123456"
if ($Action -eq 'Start' -and !$NoBrowser) { Start-Process $url }
