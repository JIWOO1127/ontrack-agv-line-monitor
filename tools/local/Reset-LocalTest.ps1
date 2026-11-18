[CmdletBinding()]
param(
    [string]$RuntimeDir = (Join-Path $PSScriptRoot '..\..\..\local-runtime'),
    [string]$PgBin = 'C:\Program Files\PostgreSQL\18\bin',
    [switch]$Apply
)
$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# This helper targets only the isolated native stack created by Start-Local.ps1.
# It never stops running applications, changes flows, or sends hardware commands.
$runtime = [IO.Path]::GetFullPath((Resolve-Path -LiteralPath $RuntimeDir).Path)
$pgdata = [IO.Path]::GetFullPath((Resolve-Path -LiteralPath (Join-Path $runtime 'pgdata')).Path)
$context = [IO.Path]::GetFullPath((Join-Path $runtime 'node-red\context'))
$backupRoot = [IO.Path]::GetFullPath((Join-Path $runtime 'reset-backups'))
foreach ($target in @($context, $backupRoot)) {
    if (-not $target.StartsWith($runtime.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase)) {
        throw 'Reset paths must remain inside RuntimeDir.'
    }
}
foreach ($file in @('Start-Local.ps1', 'stack.cjs', 'pgdata\PG_VERSION', 'mosquitto.conf')) {
    if (-not (Test-Path -LiteralPath (Join-Path $runtime $file))) {
        throw "Not an initialized OnTrack local runtime: missing $file"
    }
}
$config = Get-Content -LiteralPath (Join-Path $runtime 'mosquitto.conf') -Raw
if ($config -notmatch '(?m)^listener 11883 127\.0\.0\.1\s*$' -or
    $config -notmatch '(?m)^persistence false\s*$' -or
    $config -match '(?m)^include_dir\s') {
    throw 'Expected isolated MQTT 127.0.0.1:11883 with persistence false and no include_dir.'
}
$psql = Join-Path $PgBin 'psql.exe'
$pgDump = Join-Path $PgBin 'pg_dump.exe'
foreach ($exe in @($psql, $pgDump)) {
    if (-not (Test-Path -LiteralPath $exe)) { throw "Missing PostgreSQL tool: $exe" }
}
$dbArgs = @('-h', '127.0.0.1', '-p', '15433', '-U', 'team3', '-d', 'team3', '-w')
function Query([string]$Sql) {
    $result = @(& $psql @dbArgs -X -A -t -v ON_ERROR_STOP=1 -c $Sql)
    if ($LASTEXITCODE -ne 0) { throw 'Local DB command failed; no further reset steps executed.' }
    return ($result -join "`n").Trim()
}
$actualData = Query 'SHOW data_directory;'
if ([IO.Path]::GetFullPath($actualData).TrimEnd('\') -ine $pgdata.TrimEnd('\')) {
    throw 'DB data_directory does not match RuntimeDir/pgdata; refusing reset.'
}

. (Join-Path $PSScriptRoot 'Reset-Plan.ps1')
$hasEquipMessages = (Query "SELECT to_regclass('public.equip_event_message') IS NOT NULL;") -eq 't'
$plan = Get-LocalResetPlan -IncludeEquipMessages:$hasEquipMessages
$sql = $plan.sql
Write-Host 'Target: isolated local DB 127.0.0.1:15433/team3'
Write-Host 'Reset: production plans, vehicles, equipment/line/AGV snapshots, tasks, alerts, DAS context.'
Write-Host 'Preserve: users/login, master-data files, Flyway history, Node-RED flows/settings/credentials.'
Write-Host (Query $plan.countSql)
if (-not $Apply) {
    Write-Host 'PREVIEW ONLY: nothing stopped, removed, or changed. Use -Apply after stopping the stack.'
    exit 0
}

# Require offline producers/consumers: an in-memory state could immediately refill the DB.
foreach ($port in @(11883, 1882, 14840, 8080, 5173)) {
    $client = New-Object Net.Sockets.TcpClient
    try {
        $pending = $client.ConnectAsync('127.0.0.1', $port)
        if ($pending.Wait(500) -and $client.Connected) {
            throw "Port $port is still running. Stop the local stack first: node `"$runtime\stack.cjs`" stop"
        }
    } catch [AggregateException] {
        # Connection refused means the service is stopped.
    } finally { $client.Dispose() }
}
$stateFile = Join-Path $runtime 'processes.json'
if (Test-Path -LiteralPath $stateFile) {
    $state = Get-Content -LiteralPath $stateFile -Raw | ConvertFrom-Json
    foreach ($entry in $state.PSObject.Properties) {
        $proc = Get-CimInstance Win32_Process -Filter "ProcessId = $([int]$entry.Value.pid)"
        if ($proc -and $proc.CommandLine) {
            foreach ($arg in $entry.Value.args) {
                if ($arg -like '*ontrack*' -and $proc.CommandLine.Contains([string]$arg)) {
                    throw "Tracked service $($entry.Name) is still running. Stop the local stack first."
                }
            }
        }
    }
}
if (Test-Path -LiteralPath $context) {
    $contextItem = Get-Item -LiteralPath $context
    if ($contextItem.Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Node-RED context must not be a link/junction.'
    }
}
if ((Get-Item -LiteralPath (Join-Path $runtime 'node-red')).Attributes -band [IO.FileAttributes]::ReparsePoint) {
    throw 'Node-RED user directory must not be a link/junction.'
}
if (Test-Path -LiteralPath $backupRoot) {
    if ((Get-Item -LiteralPath $backupRoot).Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw 'Backup directory must not be a link/junction.'
    }
}
$backup = Join-Path $backupRoot ((Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + [guid]::NewGuid().ToString('N').Substring(0, 8))
New-Item -ItemType Directory -Path $backup -Force | Out-Null
$dump = Join-Path $backup 'team3-before-reset.dump'
& $pgDump @dbArgs -Fc -f $dump
if ($LASTEXITCODE -ne 0 -or -not (Test-Path -LiteralPath $dump) -or (Get-Item -LiteralPath $dump).Length -eq 0) {
    throw 'DB backup failed. No records were reset.'
}
# Move rather than recursively delete. Both resolved paths are restricted to this runtime.
$movedContext = $false
if (Test-Path -LiteralPath $context) {
    Move-Item -LiteralPath $context -Destination (Join-Path $backup 'node-red-context')
    $movedContext = $true
}
try {
    Query $sql | Out-Null
} catch {
    if ($movedContext) { Move-Item -LiteralPath (Join-Path $backup 'node-red-context') -Destination $context }
    throw
}
Write-Host "RESET COMPLETE. Backup: $backup"
Write-Host 'MQTT retained/session memory was cleared by stopping the non-persistent local broker.'
Write-Host 'Start the stack again, refresh the browser, then upload/release a new test plan.'
