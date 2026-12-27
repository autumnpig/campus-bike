# 只在本次 PowerShell 进程中设置工具路径。
function Install-Archive($Name, $Url, $Hash, $Folder) {
    $homePath = Join-Path $tools $Folder
    if (!(Test-Path -LiteralPath $homePath)) {
        $archive = Join-Path $tools "$Name.zip"
        $partial = Join-Path $tools ([guid]::NewGuid().ToString('N'))
        Write-Host "正在下载并校验 $Name ..."
        $ProgressPreference = 'SilentlyContinue'
        if (!(Test-Path -LiteralPath $archive) -or (Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $Hash) {
            Invoke-WebRequest -UseBasicParsing -Uri $Url -OutFile $archive
        }
        if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash -ne $Hash) {
            throw "$Name 安装包 SHA256 校验失败。"
        }
        Expand-Archive -LiteralPath $archive -DestinationPath $partial
        Move-Item -LiteralPath (Join-Path $partial $Folder) -Destination $homePath
        Remove-Item -LiteralPath $partial
        Remove-Item -LiteralPath $archive
    }
    return $homePath
}

function Set-WindowsTools {
    if (![Environment]::Is64BitProcess -or $env:PROCESSOR_ARCHITECTURE -notin 'AMD64','ARM64') {
        throw '请在支持 x64 程序的 Windows 上使用 64 位 PowerShell。'
    }
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    $tools = (New-Item -ItemType Directory -Force -Path '.work\tools').FullName
    $vc = Get-ItemProperty 'HKLM:\SOFTWARE\Microsoft\VisualStudio\14.0\VC\Runtimes\x64' -ErrorAction SilentlyContinue
    if (!$vc -or $vc.Installed -ne 1 -or $vc.Minor -lt 40) {
        $exe = Join-Path $tools 'vc_redist.x64.exe'
        Invoke-WebRequest -UseBasicParsing -Uri 'https://aka.ms/vs/17/release/vc_redist.x64.exe' -OutFile $exe
        $signature = Get-AuthenticodeSignature -LiteralPath $exe
        if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.GetNameInfo('SimpleName',$false) -ne 'Microsoft Corporation') {
            throw 'Microsoft Visual C++ 运行库签名验证失败。'
        }
        Write-Host '请在 Windows 中确认安装 Microsoft Visual C++ x64 运行库。'
        $setup = Start-Process -FilePath $exe -ArgumentList '/install','/norestart' -Verb RunAs -Wait -PassThru
        if ($setup.ExitCode -eq 3010) { throw '请重启 Windows 后再次执行启动命令。' }
        if ($setup.ExitCode) { throw "运行库安装失败，代码 $($setup.ExitCode)" }
    }

    $javac = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($javac -and (Split-Path (Split-Path $javac.Source) -Leaf) -eq 'bin' -and (& javac.exe -version) -match '^javac 21\.') {
        $jdk = Split-Path (Split-Path $javac.Source)
    } else {
        $jdk = Install-Archive 'Temurin21' 'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.zip' 'bbebea1469996b276683c9299c227b294f85c847039c82633218186a4ad4fbf2' 'jdk-21.0.13.1+2'
    }
    $env:JAVA_HOME = $jdk
    $env:Path = "$jdk\bin;$env:Path"
    if (!(Get-Command node.exe -ErrorAction SilentlyContinue) -or
        !(Get-Command npm.cmd -ErrorAction SilentlyContinue) -or
        (& node.exe --version) -notmatch '^v24\.') {
        $nodeDir = Install-Archive 'Node24' 'https://nodejs.org/dist/v24.24.0/node-v24.24.0-win-x64.zip' '97cde0e6f2bfc44422cdb37ea507ca06f257b8bd70852ee532d44684e46561fc' 'node-v24.24.0-win-x64'
        $env:Path = "$nodeDir;$env:Path"
    }
    $server = Get-Command mysqld.exe -ErrorAction SilentlyContinue
    if ($server) { $mysqlBin = Split-Path $server.Source }
    if (!(Test-Path -LiteralPath (Join-Path $tools 'mysql-8.4.13.1-winx64')) -and
        $server -and (& mysqld.exe --no-defaults --version) -match 'Ver 8\.[04]\.' -and
        (Test-Path -LiteralPath (Join-Path $mysqlBin 'mysql.exe')) -and
        (Test-Path -LiteralPath (Join-Path $mysqlBin 'mysqladmin.exe'))) {
        Write-Host '使用已有的 MySQL 8 程序。'
    } else {
        $mysqlDir = Install-Archive 'MySQL84' 'https://cdn.mysql.com/Downloads/MySQL-8.4/mysql-8.4.13.1-winx64.zip' 'b96b13299bd0e74deaf543ae77d7aea5dac57bfae24ae30902d8899912a43382' 'mysql-8.4.13.1-winx64'
        $mysqlBin = Join-Path $mysqlDir 'bin'
    }
    $env:Path = "$mysqlBin;$env:Path"
}
