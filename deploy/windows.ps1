param(
    [ValidateSet('Start', 'Stop', 'Reset', 'Resume')]
    [string]$Action = 'Start',
    [ValidateSet('Features', 'Wsl', 'Desktop')]
    [string]$Stage
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
Set-Location -LiteralPath (Split-Path $PSScriptRoot)
if ($env:OS -ne 'Windows_NT' -or -not [Environment]::Is64BitProcess) {
    throw '请在 Windows 中使用 64 位 PowerShell。'
}

$resumeLink = Join-Path ([Environment]::GetFolderPath('Startup')) 'CampusBikeDemoResume.lnk'
if (Test-Path -LiteralPath $resumeLink) {
    $link = (New-Object -ComObject WScript.Shell).CreateShortcut($resumeLink)
    if (!$link.Arguments.Contains('"' + $PSCommandPath + '"')) {
        throw '已有另一个项目目录登记了重启任务，请先完成该任务。'
    }
    if ((Get-Item -LiteralPath $resumeLink).LastWriteTime -ge (Get-CimInstance Win32_OperatingSystem).LastBootUpTime) {
        throw '系统正在等待重启，请保存工作并重启 Windows。'
    }
    Remove-Item -LiteralPath $resumeLink
}
if ($Action -eq 'Resume') {
    $logs = New-Item -ItemType Directory -Path '.work\docker' -Force
    Start-Transcript -LiteralPath (Join-Path $logs.FullName 'resume.log') -Append | Out-Null
}
$desktopPaths = @(
    "$env:LOCALAPPDATA\Programs\DockerDesktop\Docker Desktop.exe"
    "$env:ProgramFiles\Docker\Docker\Docker Desktop.exe"
)

function Request-Restart([string]$Completed) {
    if ($Stage -eq $Completed) {
        throw '重启后安装仍要求重启，请检查 Windows 更新和虚拟化设置。'
    }
    $link = (New-Object -ComObject WScript.Shell).CreateShortcut($resumeLink)
    $link.TargetPath = "$env:SystemRoot\System32\WindowsPowerShell\v1.0\powershell.exe"
    $link.Arguments = '-NoProfile -ExecutionPolicy Bypass -File "{0}" Resume {1}' -f $PSCommandPath, $Completed
    $link.WorkingDirectory = (Get-Location).Path
    $link.Save()
    Add-Type -AssemblyName System.Windows.Forms
    $choice = [Windows.Forms.MessageBox]::Show(
        '请保存所有工作。现在重启 Windows 吗？选择否可稍后自行重启。使用同一账户登录后将自动继续部署。',
        '校骑潮汐', 'YesNo', 'Question', 'Button2')
    if ($choice -eq 'Yes') {
        & shutdown.exe /r /t 0
        if ($LASTEXITCODE -ne 0) { throw '请手动重启 Windows。' }
    }
    Write-Host '等待系统重启。请保留当前项目目录。'
    exit 0
}

function Test-WslVersion {
    $version = & "$env:SystemRoot\System32\wsl.exe" --version
    if ($LASTEXITCODE) { return $false }
    $output = ($version -join ' ') -replace '\x00',''
    return ($output -match '\b(\d+\.\d+\.\d+(?:\.\d+)?)\b' -and [version]$Matches[1] -ge [version]'2.1.5')
}

function Install-Wsl {
    $os = Get-CimInstance Win32_OperatingSystem
    $build = [int]$os.BuildNumber
    if ($os.ProductType -ne 1 -or $build -lt 19045 -or ($build -ge 22000 -and $build -lt 22631)) {
        throw '请检查 Docker Desktop 对 Windows 版本的要求并更新系统。'
    }
    if (!(Get-CimInstance Win32_ComputerSystem).HypervisorPresent -and
        !(Get-CimInstance Win32_Processor | Select-Object -First 1).VirtualizationFirmwareEnabled) {
        throw '请在 BIOS/UEFI 中开启硬件虚拟化后重新启动。'
    }
    $restart = $false
    foreach ($feature in 'VirtualMachinePlatform', 'Microsoft-Windows-Subsystem-Linux') {
        $item = Get-CimInstance Win32_OptionalFeature -Filter "Name='$feature'"
        if (!$item) { throw "系统缺少功能 $feature，请检查 Windows 版本。" }
        if ($item.InstallState -eq 1) { continue }
        Write-Host "正在启用 $feature，请确认 Windows 管理员授权。"
        $result = Start-Process "$env:SystemRoot\System32\dism.exe" -Verb RunAs -Wait -PassThru -ArgumentList @(
            '/Online', '/Enable-Feature', "/FeatureName:$feature", '/All', '/NoRestart')
        if ($result.ExitCode -notin 0,3010) { throw "启用 $feature 失败，代码 $($result.ExitCode)" }
        $restart = $true
    }
    if ($restart) { Request-Restart Features }
    if (Test-WslVersion) { return }
    Write-Host '正在安装或更新 WSL 2…'
    $wsl = "$env:SystemRoot\System32\wsl.exe"
    $update = Start-Process $wsl -Verb RunAs -Wait -PassThru -ArgumentList '--update','--web-download'
    if ($update.ExitCode -eq 3010) { Request-Restart Wsl }
    if ($update.ExitCode) { throw "WSL 更新失败，代码 $($update.ExitCode)" }
    if (!(Test-WslVersion)) { throw '请检查 WSL 安装状态，要求版本 2.1.5 或更高。' }
}

function Find-Desktop {
    $desktopPaths | Where-Object { Test-Path -LiteralPath $_ } | Select-Object -First 1
}

function Install-Desktop {
    $arch = switch ($env:PROCESSOR_ARCHITECTURE) {
        'AMD64' { 'amd64' }
        'ARM64' { 'arm64' }
        default { throw '当前处理器架构不支持 Docker Desktop。' }
    }
    $folder = New-Item -ItemType Directory -Path '.work\docker' -Force
    $installer = Join-Path $folder.FullName 'DockerDesktopInstaller.exe'
    $ProgressPreference = 'SilentlyContinue'
    Write-Host '正在下载并检查 Docker Desktop 官方安装程序…'
    Invoke-WebRequest -UseBasicParsing -Uri "https://desktop.docker.com/win/main/$arch/Docker%20Desktop%20Installer.exe" -OutFile $installer
    $signature = Get-AuthenticodeSignature -LiteralPath $installer
    if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.GetNameInfo('SimpleName', $false) -notmatch '^Docker,? Inc\.?$') {
        throw 'Docker 安装程序的签名验证失败。'
    }
    $setup = Start-Process $installer -Wait -PassThru -ArgumentList 'install','--user','--quiet','--backend=wsl-2'
    if ($setup.ExitCode -eq 3010) { Request-Restart Desktop }
    if ($setup.ExitCode) { throw "Docker Desktop 安装失败，代码 $($setup.ExitCode)" }
}

function Connect-Desktop {
    $desktop = Find-Desktop
    if (!$desktop) {
        if ($Action -in 'Stop','Reset') { throw '未找到 Docker Desktop。' }
        Install-Wsl
        Install-Desktop
        $desktop = Find-Desktop
        if (!$desktop) { throw '未找到安装后的 Docker Desktop。' }
    }
    $bin = Join-Path (Split-Path $desktop) 'resources\bin'
    $env:Path = "$bin;$env:Path"
    $env:COMPOSE_DISABLE_ENV_FILE = '1'
    $engine = & docker.exe --context desktop-linux info --format '{{.OSType}}'
    if ($LASTEXITCODE -eq 0 -and $engine -eq 'linux') { return }
    if ($Action -in 'Start','Resume' -and !(Test-WslVersion)) { Install-Wsl }
    if (!(Get-Process -Name 'Docker Desktop' -ErrorAction SilentlyContinue)) {
        Start-Process -FilePath $desktop
    }
    Write-Host '正在等待 Docker Desktop，请在首次启动窗口中阅读并确认许可协议。'
    $deadline = (Get-Date).AddMinutes(10)
    do {
        $engine = & docker.exe --context desktop-linux info --format '{{.OSType}}'
        if ($LASTEXITCODE -eq 0 -and $engine -eq 'linux') { return }
        Start-Sleep -Seconds 5
    } while ((Get-Date) -lt $deadline)
    throw 'Docker Desktop 启动超时，请检查 WSL 版本和 Linux 容器模式。'
}

function Invoke-Compose {
    & docker.exe --context desktop-linux compose -p campus-bike-demo -f compose.yaml @args
    if ($LASTEXITCODE) { throw "Docker Compose 执行失败，代码 $LASTEXITCODE" }
}

Connect-Desktop
if ($Action -eq 'Stop') {
    Invoke-Compose down
    Write-Host '项目已停止，数据库已保留。'
    exit 0
}
if ($Action -eq 'Reset') {
    Invoke-Compose build
    Invoke-Compose pull --policy missing db
    $answer = Read-Host '将永久删除 campus-bike-demo 的全部演示数据并重新初始化。输入 RESET 确认'
    if ($answer -cne 'RESET') { Write-Host '已取消重置。'; exit 0 }
    Invoke-Compose down --volumes
    Invoke-Compose up -d --no-build --pull never --wait --wait-timeout 420
} else {
    Invoke-Compose up -d --build --wait --wait-timeout 420
}
# Spring 的 HTTP 端口可能在初始场景事务提交之前开放。
$deadline = (Get-Date).AddMinutes(1)
do {
    $ready = Invoke-Compose exec -T db sh -c 'MYSQL_PWD=$MYSQL_PASSWORD mysql -u$MYSQL_USER -N -e ''SELECT COUNT(*) FROM campus_bike.simulation_state WHERE id=1'''
    if ($ready -eq '1') { break }
    if ((Get-Date) -ge $deadline) { throw '等待初始场景写入数据库超时。' }
    Start-Sleep -Seconds 1
} while ($true)
$address = Invoke-Compose port web 80
if ($address -notmatch '^127\.0\.0\.1:\d+$') { throw "网页监听地址异常 $address" }
$url = "http://$address"
& "$PSScriptRoot\verify.ps1" $url
Write-Host "访问地址 $url    账号 admin    密码 123456"
Start-Process $url
if ($Action -eq 'Resume') { Stop-Transcript | Out-Null }
