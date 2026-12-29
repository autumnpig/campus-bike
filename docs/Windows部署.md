# 在 Windows 上运行校骑潮汐

## 交给 Agent 部署

打开能在这台 Windows 电脑上执行 PowerShell、下载文件和启动软件的 Agent，发送以下内容。

> 请在我的 Windows 电脑上部署 https://github.com/autumnpig/campus-bike

默认分支 `main` 包含 [Agent 部署指令](../AGENTS.md)。电脑没有 Git 时可以直接下载 ZIP。Agent 会在本机完成安装和验证。请使用支持 x64 程序的 64 位 Windows 和当前用户的 PowerShell，保持网络畅通，为安装包、构建和数据库预留数 GB 空间。

## 本机原生部署

也可在 GitHub 首页点击 **Code → Download ZIP**，完整解压到当前用户的短路径目录。在包含 `campus_bike.sql` 的目录打开 PowerShell，执行以下命令。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Start
```

1. 脚本检查 Visual C++ x64 运行库、JDK 21、Node.js 24、npm 和 MySQL 8。缺少运行库时请在微软安装窗口中确认。若系统要求重启，请先保存工作，重新登录后在原目录再次执行启动命令。
2. 缺少的 JDK、Node.js 和 MySQL 程序会自动下载、校验并解压到 `.work/tools`。工具路径只对本次启动及子进程生效。Maven Wrapper 和 npm 分别构建后端和前端。
3. 首次启动在 `.work/native` 创建专用 MySQL 实例并导入快照，仿真暂停在 **07:42**。原有 MySQL 服务、数据库和项目根目录的 `.env` 保持原样。每个源码目录单独保存进度，请保留整个目录，尤其是 `.work/native` 中的数据和凭据。
4. 服务自动选择本机空闲端口，验证通过后打开浏览器。使用 **admin** 和 **123456** 登录。系统包含 24 个站点、720 辆单车和 3 辆调度车。

查询当前网址并重新验证时执行以下命令。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Verify
```

关闭浏览器后服务仍会运行。停止服务并保留数据时执行以下命令。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\native.ps1 Stop
```

运行期间再次执行 `Start` 会复用现有服务。更新源码后先执行 `Stop`，再执行 `Start` 重新构建。

### 原生部署故障排查

- **安装或构建中断**。检查是否能访问 GitHub、Microsoft、nodejs.org、cdn.mysql.com、Maven Central 和 npm。遇到签名或校验值不匹配时停止运行，核对官方安装包。
- **服务启动失败**。查看 `.work/native/service.log` 和 `.work/native/mysql.log`。请隐藏日志中的本机路径和敏感内容，切勿分享 `credentials.json`。若提示数据库初始化中断，请保留完整数据目录并检查 MySQL 日志。
- **网页没有打开**。使用 `Verify` 取得当前网址。重启后请使用新输出的端口。
