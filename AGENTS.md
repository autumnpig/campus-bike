# Windows 本机演示部署

使用者要求在 Windows 上部署、运行或体验本项目时，默认执行本机原生部署。完成下载、环境检查、依赖安装、数据库导入、启动和验收。需要能够操作目标电脑的 Agent。仅在使用者明确指定 Docker 时采用 [Docker 教程](docs/Windows部署.md#docker)。阅读、审查或修改仓库时无需安装软件。

## 获取源码

在目标电脑使用当前用户的 64 位 Windows PowerShell，在可交互的桌面会话中运行。仓库默认分支为 `main`。优先复用已下载的完整项目目录，保留本地修改和 `.work` 中的数据。仅在首次下载时执行下列命令。使用短路径，避免放入同步盘或共享目录。

```powershell
$ErrorActionPreference = 'Stop'
$destination = Join-Path $env:LOCALAPPDATA 'campus-bike'
if (Test-Path -LiteralPath $destination) {
    throw '目录已存在，请检查能否复用该项目。若目录属于其他项目，另选空目录。'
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

从 ZIP 解压时源码根目录为 `$destination\campus-bike-main`。确认存在 `deploy/native.ps1`、`deploy/windows-tools.ps1`、`deploy/launch.mjs`、`deploy/verify.ps1`、`campus_bike.sql`、`backend/mvnw.cmd`、`web/native.mjs` 和 `web/package-lock.json`。

## 执行与验收

在项目根目录用普通用户权限执行以下命令。首次运行需要联网，请给下载和构建留出时间。若缺少 Microsoft Visual C++ 运行库，提示使用者本人处理安装窗口和管理员授权。系统明确要求重启时，请本人保存工作并重启，登录后从同一目录再次执行命令。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Start
if ($LASTEXITCODE) { throw '原生部署未完成，请检查命令输出和本机日志。' }
```

- 自动检测 JDK 21、Node.js 24、npm、MySQL 8 和 Visual C++ x64 运行库。缺少的开发工具会从官方来源下载到 `.work/tools` 并校验 SHA256。Maven 由项目自带的 Wrapper 提供。
- 脚本在 `.work/native` 创建独立的 MySQL 数据目录和随机凭据。首次启动导入 `campus_bike.sql`，检查快照时间 07:42、6 个作息事件和 9 条骑行记录。再次启动保留当前进度。无需填写 `.env` 或取得用户现有的 MySQL 密码。
- 服务仅监听 `127.0.0.1`。脚本验证网页、健康接口、管理员登录、会话、24 个站点、3 辆调度车和 720 辆单车守恒，随后打开浏览器。以实际输出的网址为准。已启动时可单独复核。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Verify
if ($LASTEXITCODE) { throw '部署验证失败' }
```

仅在验证通过后报告成功。提供实际网址、演示账号 `admin`、密码 `123456`、仿真时间、源码位置和停止命令。保持服务运行。失败时依据 [Windows 教程](docs/Windows部署.md) 检查启动输出和本机日志，修复后重新验证。遇到组织策略限制时停止并说明原因。

## 数据范围

使用者要求停止时执行 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Stop`。保留现有数据库、服务、配置和项目目录。禁止上传或展示凭据、清空数据、把 SQL 导入电脑已有的 MySQL 实例或开放局域网端口。根目录三个批处理文件用于 Docker，原生部署时不要执行。
