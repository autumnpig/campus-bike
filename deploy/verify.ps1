param([Parameter(Mandatory)][uri]$Url)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest
if ($Url.Scheme -ne 'http' -or $Url.Host -ne '127.0.0.1') { throw '只允许检查本机演示服务。' }
$base = $Url.GetLeftPart([UriPartial]::Authority)
$options = @{ UseBasicParsing = $true; TimeoutSec = 20; MaximumRedirection = 0 }
$page = Invoke-WebRequest "$base/login" @options
if (!$page.Content.Contains('id="app"')) { throw '登录页面加载失败。' }
$health = Invoke-RestMethod "$base/api/health" @options
if ($health.code -ne 0 -or !$health.data.ready) { throw '后端尚未就绪。' }
$body = @{ username = 'admin'; password = '123456' } | ConvertTo-Json
$login = Invoke-RestMethod "$base/api/auth/login" @options -Method Post -ContentType 'application/json' -Body $body -SessionVariable session
if ($login.code -ne 0 -or $login.data.username -ne 'admin') { throw '管理员登录失败。' }
$dashboard = Invoke-RestMethod "$base/api/dashboard" @options -WebSession $session
if ($dashboard.code -ne 0) { throw '无法读取调度首页。' }
$data = $dashboard.data
if ($data.stations.Count -ne 24 -or $data.trucks.Count -ne 3 -or
    $data.conservation.total -ne 720 -or !$data.conservation.conserved) {
    throw '请检查站点、调度车和单车总数。'
}
Invoke-RestMethod "$base/api/auth/logout" @options -WebSession $session -Method Post | Out-Null
Write-Host "验证通过，24 个站点、720 辆单车、3 辆调度车，仿真时间 $($data.simulation.simAt)"
