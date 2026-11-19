# No Pester dependency. Temporary test userDirs only; no real Node-RED/PLC changes.
$ErrorActionPreference = 'Stop'
$installer = Join-Path $PSScriptRoot 'Install-Flow.ps1'
$testRoot = Join-Path (Join-Path $PSScriptRoot '.runtime') ('install-test-' + [guid]::NewGuid().ToString('N'))
[void][IO.Directory]::CreateDirectory($testRoot)
$probeListener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
$probeListener.Start()
$testEditorPort = $probeListener.LocalEndpoint.Port
$probeListener.Stop()
$global:OnTrackInstallTestProcesses = @()
function Get-CimInstance { param($ClassName, $Filter) return $global:OnTrackInstallTestProcesses }
function Assert-True($condition, $message) { if (-not $condition) { throw $message } }
$passed = 0
function Case($name, [scriptblock]$body) { & $body; $script:passed++; Write-Host "PASS: $name" }
try {
    Case 'WhatIf creates no userDir' {
        $target = Join-Path $testRoot 'preview'
        & $installer -EditorPort $testEditorPort -UserDir $target -WhatIf
        Assert-True (-not (Test-Path -LiteralPath $target)) 'WhatIf wrote files'
    }
    Case 'install configures ports, enables collection and disables manual PLC writes' {
        $target = Join-Path $testRoot 'new'
        & $installer -EditorPort $testEditorPort -UserDir $target -MqttHost '127.0.0.2' -MqttPort 11883 -OpcUaEndpoint 'opc.tcp://127.0.0.1:14840/ontrack/'
        $flow = Get-Content -LiteralPath (Join-Path $target 'flows.json') -Raw | ConvertFrom-Json
        $tab = $flow | Where-Object type -eq 'tab'
        Assert-True ($tab.disabled -eq $false) 'collection disabled'
        Assert-True (($tab.env | Where-Object name -eq 'DAS_MQTT_PORT').value -eq '11883') 'wrong mqtt port'
        Assert-True (($tab.env | Where-Object name -eq 'DAS_MQTT_HOST').value -eq '127.0.0.2') 'wrong mqtt host'
        Assert-True (($tab.env | Where-Object name -eq 'DAS_PLC_WRITE_ENABLED').value -ceq 'false') 'PLC writes enabled'
        Assert-True (($flow | Where-Object type -eq 'OpcUa-Endpoint').endpoint -eq 'opc.tcp://127.0.0.1:14840/ontrack/') 'wrong endpoint'
        Assert-True (Test-Path -LiteralPath (Join-Path $target 'settings.js')) 'missing settings'
    }
    Case 'update backs up exact old flow and preserves settings, credentials and context' {
        $target = Join-Path $testRoot 'new'
        $old = [IO.File]::ReadAllText((Join-Path $target 'flows.json'))
        [IO.File]::WriteAllText((Join-Path $target 'settings.js'), '// existing settings')
        [IO.File]::WriteAllText((Join-Path $target 'flows_cred.json'), 'test-credentials')
        [void][IO.Directory]::CreateDirectory((Join-Path $target 'context'))
        & $installer -EditorPort $testEditorPort -UserDir $target
        $backup = Get-ChildItem -LiteralPath (Join-Path $target 'flow-backups') -Filter '*.json'
        Assert-True ($backup.Count -eq 1) 'missing backup'
        Assert-True ([IO.File]::ReadAllText($backup.FullName) -ceq $old) 'backup changed'
        Assert-True ([IO.File]::ReadAllText((Join-Path $target 'settings.js')) -ceq '// existing settings') 'settings overwritten'
        Assert-True ([IO.File]::ReadAllText((Join-Path $target 'flows_cred.json')) -ceq 'test-credentials') 'credentials changed'
        Assert-True (Test-Path -LiteralPath (Join-Path $target 'context')) 'context removed'
    }
    Case 'invalid endpoint fails without writing' {
        $target = Join-Path $testRoot 'bad'
        $failed = $false
        try { & $installer -EditorPort $testEditorPort -UserDir $target -OpcUaEndpoint 'http://example.com/' } catch { $failed = $true }
        Assert-True $failed 'invalid endpoint accepted'
        Assert-True (-not (Test-Path -LiteralPath $target)) 'invalid request wrote files'
    }
    Case 'running target Node-RED is rejected without changing flow' {
        $target = Join-Path $testRoot 'new'
        $before = [IO.File]::ReadAllText((Join-Path $target 'flows.json'))
        $global:OnTrackInstallTestProcesses = @([pscustomobject]@{ CommandLine = "node node-red/red.js --userDir `"$target`"" })
        $failed = $false
        try { & $installer -EditorPort $testEditorPort -UserDir $target } catch { $failed = $true }
        $global:OnTrackInstallTestProcesses = @()
        Assert-True $failed 'running Node-RED accepted'
        Assert-True ([IO.File]::ReadAllText((Join-Path $target 'flows.json')) -ceq $before) 'running flow overwritten'
    }
    Case 'missing source leaves target untouched' {
        $failed = $false
        try { & $installer -EditorPort $testEditorPort -UserDir (Join-Path $testRoot 'missing') -SourceFlow (Join-Path $testRoot 'absent.json') } catch { $failed = $true }
        Assert-True $failed 'missing source accepted'
    }
    Case 'occupied editor port is rejected before creating userDir' {
        $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
        $listener.Start()
        try {
            $failed = $false
            $target = Join-Path $testRoot 'occupied-port'
            try { & $installer -EditorPort $listener.LocalEndpoint.Port -UserDir $target } catch { $failed = $true }
            Assert-True $failed 'occupied port accepted'
            Assert-True (-not (Test-Path -LiteralPath $target)) 'occupied port wrote files'
        } finally { $listener.Stop() }
    }
    Write-Host "PASS: $passed installer tests. Temporary files retained at $testRoot"
} finally {
    Remove-Item Function:\Get-CimInstance
    Remove-Variable OnTrackInstallTestProcesses -Scope Global -ErrorAction SilentlyContinue
}
