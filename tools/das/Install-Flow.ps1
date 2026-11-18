[CmdletBinding(SupportsShouldProcess)]
param(
    [Parameter(Mandatory)][ValidateNotNullOrEmpty()][string]$UserDir,
    [ValidateNotNullOrEmpty()][string]$MqttHost = '127.0.0.1',
    [ValidateRange(1, 65535)][int]$MqttPort = 1883,
    [ValidateNotNullOrEmpty()][string]$OpcUaEndpoint = 'opc.tcp://127.0.0.1:4840/ontrack/',
    [ValidateRange(1, 65535)][int]$EditorPort = 1882,
    [string]$SourceFlow = (Join-Path $PSScriptRoot 'ontrack-das-integrated.json')
)
$ErrorActionPreference = 'Stop'
$utf8 = [Text.UTF8Encoding]::new($false)
$target = [IO.Path]::GetFullPath($UserDir)
if ($target.TrimEnd('\', '/') -eq [IO.Path]::GetPathRoot($target).TrimEnd('\', '/')) {
    throw 'UserDir must be a dedicated Node-RED folder, not a drive root.'
}
$endpoint = $null
if (-not [Uri]::TryCreate($OpcUaEndpoint, [UriKind]::Absolute, [ref]$endpoint) -or $endpoint.Scheme -ne 'opc.tcp' -or -not $endpoint.Host) {
    throw 'OpcUaEndpoint must be an absolute opc.tcp:// address.'
}
if ($MqttHost -match '[\s/\\]' -or $MqttHost.Contains('://')) { throw 'MqttHost must contain a hostname/IP only.' }
if (-not (Test-Path -LiteralPath $SourceFlow -PathType Leaf)) { throw "Source flow not found: $SourceFlow" }
$flowPath = Join-Path $target 'flows.json'
$settingsPath = Join-Path $target 'settings.js'
$backupDir = Join-Path $target 'flow-backups'
foreach ($p in @($target, $flowPath, $settingsPath, $backupDir)) {
    if (Test-Path -LiteralPath $p) {
        $item = Get-Item -LiteralPath $p -Force
        if ($item.Attributes -band [IO.FileAttributes]::ReparsePoint) { throw "Refusing linked target: $p" }
    }
}
if ((Test-Path -LiteralPath $target) -and -not (Test-Path -LiteralPath $target -PathType Container)) { throw 'UserDir is not a directory.' }
if ((Test-Path -LiteralPath $flowPath) -and -not (Test-Path -LiteralPath $flowPath -PathType Leaf)) { throw 'flows.json is not a file.' }

# Read-only process and port checks. Never kills apps or writes to a PLC.
$processes = @(Get-CimInstance Win32_Process -Filter "Name = 'node.exe'")
foreach ($process in $processes) {
    $line = [string]$process.CommandLine
    if ($line -match '(?i)node-red|[/\\]red\.js') {
        $normalized = $line.Replace('/', '\')
        if ($normalized.IndexOf($target.Replace('/', '\'), [StringComparison]::OrdinalIgnoreCase) -ge 0 -or $line -notmatch '(?i)--userDir') {
            throw "Node-RED may be using this userDir. Stop it before updating: $target"
        }
    }
}
$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
$listening = @($listeners | Where-Object Port -eq $EditorPort).Count -gt 0
if ($listening) { throw "Port $EditorPort is in use. Stop Node-RED before updating; no files changed." }

$flow = @(Get-Content -LiteralPath $SourceFlow -Raw -Encoding UTF8 | ConvertFrom-Json)
$tabs = @($flow | Where-Object type -eq 'tab')
$opc = @($flow | Where-Object type -eq 'OpcUa-Endpoint')
if ($tabs.Count -ne 1 -or $opc.Count -ne 1 -or -not ($flow | Where-Object id -eq 'plc-demo-control')) { throw 'Expected the integrated PLC demo flow with one tab and endpoint.' }
$tab = $tabs[0]
foreach ($name in @('DAS_MQTT_HOST', 'DAS_MQTT_PORT', 'DAS_PLC_WRITE_ENABLED')) {
    if (@($tab.env | Where-Object name -eq $name).Count -ne 1) { throw "Missing or duplicate tab environment variable: $name" }
}
$tab.disabled = $false
($tab.env | Where-Object name -eq 'DAS_MQTT_HOST').value = $MqttHost
($tab.env | Where-Object name -eq 'DAS_MQTT_PORT').value = [string]$MqttPort
$writeFlag = $tab.env | Where-Object name -eq 'DAS_PLC_WRITE_ENABLED'
$writeFlag.value = 'false'
$writeFlag.type = 'str'
$opc[0].endpoint = $OpcUaEndpoint
$json = ConvertTo-Json -InputObject $flow -Depth 100

Write-Host "UserDir: $target"
Write-Host "MQTT: ${MqttHost}:$MqttPort; OPC UA: $OpcUaEndpoint"
Write-Host 'Collection tab enabled; PLC manual writes DISABLED. PLC addresses unchanged.'
if ($PSCmdlet.ShouldProcess($flowPath, 'Back up existing flow and install integrated DAS flow')) {
    [void][IO.Directory]::CreateDirectory($target)
    if (Test-Path -LiteralPath $flowPath) {
        [void][IO.Directory]::CreateDirectory($backupDir)
        $backup = Join-Path $backupDir ('flows-' + (Get-Date -Format 'yyyyMMdd-HHmmss-fff') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8) + '.json')
        Copy-Item -LiteralPath $flowPath -Destination $backup
        Write-Host "Backup: $backup"
    }
    if (-not (Test-Path -LiteralPath $settingsPath)) {
        $settings = "module.exports = { uiHost: '127.0.0.1', uiPort: $EditorPort, flowFile: 'flows.json', functionExternalModules: true, contextStorage: { default: { module: 'memory' }, file: { module: 'localfilesystem', config: { flushInterval: 1 } } } };`n"
        [IO.File]::WriteAllText($settingsPath, $settings, $utf8)
        Write-Host 'Created settings.js with file context. Existing settings are never overwritten.'
    } else {
        Write-Host 'Preserved settings.js. Check functionExternalModules=true and the file context store in the guide.'
    }
    $temp = Join-Path $target ('flows-install-' + [guid]::NewGuid().ToString('N') + '.tmp')
    try {
        [IO.File]::WriteAllText($temp, $json + "`n", $utf8)
        Move-Item -LiteralPath $temp -Destination $flowPath -Force
    } finally {
        if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp }
    }
    Write-Host 'Installed. Dependencies must already be installed in this userDir (see guide).'
}
$quotedDir = $target.Replace("'", "''")
$quotedSettings = $settingsPath.Replace("'", "''")
$quotedFlow = $flowPath.Replace("'", "''")
Write-Host "Start manually: node-red --userDir '$quotedDir' --settings '$quotedSettings' --port $EditorPort '$quotedFlow'"
Write-Host "Editor: http://127.0.0.1:$EditorPort"
Write-Host 'Does not launch apps, install packages, stop services, reset data, or send PLC writes.'
