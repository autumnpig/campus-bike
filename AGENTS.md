# Windows 本机演示部署

仅在使用者明确要求部署本项目时执行。需要能够操作使用者 Windows 电脑的 Agent。云端工作区无法替使用者在本机安装软件。

## 获取源码

使用当前 Windows 用户的 64 位 PowerShell，在可交互的桌面会话中运行。仓库默认分支为 `main`。已有完整源码时直接进入根目录，保留本地修改。首次下载时执行以下命令，重启期间保留下载目录。

```powershell
$ErrorActionPreference = 'Stop'
$destination = Join-Path $HOME 'campus-bike'
if (Test-Path -LiteralPath $destination) {
    $destination = Join-Path $HOME ("campus-bike-" + [guid]::NewGuid().ToString('N'))
}
if (Get-Command git.exe -ErrorAction SilentlyContinue) {
    git.exe clone --depth 1 https://github.com/autumnpig/campus-bike.git $destination
    if ($LASTEXITCODE) { throw '下载仓库失败，请检查 GitHub 连接。' }
    Set-Location -LiteralPath $destination
} else {
    New-Item -ItemType Directory -Path $destination | Out-Null
    $archive = Join-Path $destination 'campus-bike.zip'
    Invoke-WebRequest -UseBasicParsing -Uri 'https://github.com/autumnpig/campus-bike/archive/refs/heads/main.zip' -OutFile $archive
    Expand-Archive -LiteralPath $archive -DestinationPath $destination
    Set-Location -LiteralPath (Join-Path $destination 'campus-bike-main')
}
```

检查根目录中的 `compose.yaml`、`deploy/windows.ps1`、`deploy/verify.ps1`、`backend/Dockerfile`、`web/Dockerfile`、`web/package-lock.json` 和两个源码目录。确认文件完整后直接执行部署和验收。

## 执行与验收

先阅读 [Windows 教程](docs/Windows部署.md) 和安装脚本，告知使用者可能需要确认 Windows 管理员授权、系统重启和 Docker 许可。使用普通权限运行以下命令，给下载及构建留出时间。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\windows.ps1 Start
```

- 脚本会在未安装 Docker Desktop 时配置 WSL 2，下载安装程序并检查签名。已有 Docker Desktop 时优先检查本机 Linux 引擎，按需更新 WSL。请本人处理授权和许可。遇到组织策略限制时停止并报告。
- 出现重启提示时由本人决定时间。脚本登记当前用户的一次性登录命令。此时即使退出代码为 0，部署仍在等待重启。重新登录后脚本会自动继续，避免同时启动第二次构建。Agent 会话可能随系统重启结束。
- 启动完成后，脚本通过网页入口检查登录页面、健康接口、管理员登录、会话和首页数据，随后打开浏览器。恢复 Agent 会话后，可在项目根目录独立复核。

```powershell
$address = docker --context desktop-linux compose -p campus-bike-demo -f compose.yaml port web 80
if ($LASTEXITCODE) { throw '无法取得网页地址' }
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\verify.ps1 "http://$address"
if ($LASTEXITCODE) { throw '部署验证失败' }
Write-Host "http://$address"
```

仅在验证通过后报告成功。提供实际网址、演示账号 `admin`、密码 `123456`、源码位置和停止方法。失败时按教程检查具体服务，修复后重新执行启动命令。日志中可能包含 MySQL 自动生成的密码，分享前请隐藏敏感信息。

## 数据范围

只使用本机 Docker Desktop 的 `desktop-linux` 上下文和 `campus-bike-demo` 项目。保留原有开发环境和 `.env`。同一台电脑同一用户的多个源码副本共用该演示项目。停止时运行 `停止项目.bat`。只有本人明确要求重置并亲自确认时才运行 `重置数据.bat`。禁止通过清空数据卷、清理整台电脑的 Docker 资源或开放局域网端口处理启动问题。
