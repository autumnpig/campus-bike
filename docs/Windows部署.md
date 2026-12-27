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
- **网页没有打开**。使用 `Verify` 取得当前网址。重启后请使用新输出的端口。根目录的批处理文件仅用于 Docker。

<a id="docker"></a>

## 可选的 Docker 部署

选择 Docker 时，Agent 在项目根目录运行 `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\deploy\windows.ps1 Start`。也可按以下步骤双击启动。

1. 使用支持 Docker Desktop 的 64 位 Windows 电脑。按 `Win + R`，输入 `winver` 查看版本。建议使用仍在支持期内的 Windows 11。打开任务管理器的「性能 → CPU」，确认「虚拟化」已启用。准备至少 8 GB 内存、足够的磁盘空间，以及能访问 GitHub、Docker、Docker Hub、Maven Central 和 npm 的网络。
2. 在 [GitHub 仓库首页](https://github.com/autumnpig/campus-bike) 点击 **Code → Download ZIP**。下载后右键选择「全部解压」，打开包含 `启动项目.bat` 和 `compose.yaml` 的文件夹。使用本地短路径，重启前保留该文件夹。
3. 双击 **启动项目.bat**。如果电脑上还没有 Docker Desktop，脚本会检查虚拟化，按需启用 Windows 功能，安装或更新 WSL 2，下载并验证 Docker 官方安装程序，再为当前用户安装 Docker Desktop。Java、Node.js 和 MySQL 由 Docker 提供，无需手动配置数据库。
4. 遇到管理员授权时核对程序名称。出现重启提示时先保存工作。可以选择稍后自行重启。使用同一账户登录后，Windows 会执行一次已登记的继续安装命令，随后自动清除该项。系统策略阻止自动执行时，再次双击启动脚本即可。
5. 首次打开 Docker Desktop 时请阅读许可协议，自行决定是否接受。保持 Linux 容器模式。等待命令窗口完成下载、构建、登录和数据检查。成功后浏览器会自动打开。输入用户名 **admin** 和密码 **123456**。

首次使用时，仿真暂停在 **07:29**。系统包含 24 个站点、720 辆单车、3 辆调度车和 6 个作息事件。演示账号仅供本机使用。

### Docker 日常操作

- **启动项目.bat** 会按当前源码重新构建，自动选择本机空闲端口。重新创建容器后端口可能变化。关闭网页后可再次双击启动脚本打开当前网址。
- **停止项目.bat** 会停止并移除本项目容器，保留数据库。关闭浏览器后仿真仍可继续运行，需要保留当前时刻时请先在网页暂停仿真。
- **重置数据.bat** 会先构建项目并检查数据库镜像，然后要求输入大写 `RESET`。确认后永久清空演示数据库，包括自定义配置、仿真进度和历史记录，然后启动初始场景。输入其他内容可取消。

数据保存在 Docker 数据卷 `campus-bike-demo_data` 中。同一用户的多个项目副本共用这份数据。请勿在 Docker Desktop 中删除该数据卷或执行清空全部数据的操作。项目只通过 `127.0.0.1` 提供网页入口。

### Docker 故障排查

在项目根目录的文件资源管理器地址栏输入 `powershell` 并按回车。根据提示选择对应操作。

- **虚拟化未开启**。按照电脑厂商说明进入 BIOS/UEFI，启用 Intel VT-x 或 AMD SVM。学校管理的电脑请联系管理员。
- **WSL 版本过低或 Docker Desktop 提示 WSL 异常**。执行 `wsl --version`，检查 WSL 至少为 2.1.5。使用管理员 PowerShell 执行 `wsl --update --web-download`，按系统提示重启。
- **等候 Docker 超时**。打开 Docker Desktop，完成许可确认，检查使用 Linux 容器。运行 `docker --context desktop-linux info` 和 `docker compose version`。未找到命令时重新打开 PowerShell。脚本识别官方默认的当前用户及所有用户安装目录，自定义目录需要调整 `deploy/windows.ps1` 中的 `$desktopPaths`。
- **下载或构建失败**。根据报错中的域名检查网络、公司代理或证书配置。安装程序签名验证失败时停止安装。网络恢复后重新双击启动脚本。
- **网页没有打开或地址失效**。查看当前网页端口，把输出的地址前面加上 `http://` 后在浏览器中打开。

```powershell
docker --context desktop-linux compose -p campus-bike-demo -f compose.yaml port web 80
```

- **应用启动或登录失败**。检查容器状态和最近日志。分享日志前隐藏密码、令牌等敏感内容。

```powershell
docker --context desktop-linux compose -p campus-bike-demo -f compose.yaml ps -a
docker --context desktop-linux compose -p campus-bike-demo -f compose.yaml logs --tail 80 backend web
```

- **重启后没有继续执行**。确认登录账户和项目路径未变，查看项目目录中的 `.work\docker\resume.log`，再次双击启动脚本。若需取消尚未执行的自动继续命令，按 `Win + R` 输入 `shell:startup`，仅移除指向本项目脚本的 `CampusBikeDemoResume` 快捷方式。
