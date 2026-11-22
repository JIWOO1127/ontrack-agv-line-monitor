# 프로세스·컨테이너 CPU/메모리 기록 (T3-XXX). 코드 수정 없이 backend·FMS·DB·브로커 자원을 잰다.
#   proc.csv:   epoch,pid,name,cpu_s,ws_mb   (1초마다. CPU %는 cpu_s 차이 ÷ 경과 초 ÷ 논리 코어 수)
#   docker.csv: epoch,name,cpu_pct,mem      (5초마다 docker stats --no-stream)
# 예: powershell -File tools/loadtest/measure_proc.ps1 -Pids 1234,5678 -Containers lt-db,lt-mqtt -Out <폴더> -Seconds 660
param(
    [Parameter(Mandatory = $true)][int[]]$Pids,
    [Parameter(Mandatory = $true)][string]$Out,
    [int]$Seconds = 660,
    [string[]]$Containers = @()
)

New-Item -ItemType Directory -Force $Out | Out-Null
$procFile = Join-Path $Out 'proc.csv'
$dockerFile = Join-Path $Out 'docker.csv'
if (-not (Test-Path $procFile)) { 'epoch,pid,name,cpu_s,ws_mb' | Out-File -Encoding utf8 $procFile }

$job = $null
if ($Containers.Count -gt 0) {
    if (-not (Test-Path $dockerFile)) { 'epoch,name,cpu_pct,mem' | Out-File -Encoding utf8 $dockerFile }
    $job = Start-Job -ArgumentList $Containers, $dockerFile, $Seconds -ScriptBlock {
        param($names, $file, $secs)
        $end = (Get-Date).AddSeconds($secs)
        while ((Get-Date) -lt $end) {
            $epoch = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() / 1000
            $lines = docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}}' $names
            foreach ($l in $lines) { "$epoch,$l" | Out-File -Append -Encoding utf8 $file }
            Start-Sleep -Seconds 5
        }
    }
}

$end = (Get-Date).AddSeconds($Seconds)
$next = Get-Date
while ((Get-Date) -lt $end) {
    $epoch = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds() / 1000
    $rows = foreach ($id in $Pids) {
        try {
            $p = Get-Process -Id $id -ErrorAction Stop
            '{0},{1},{2},{3:F3},{4:F1}' -f $epoch, $id, $p.ProcessName, $p.TotalProcessorTime.TotalSeconds, ($p.WorkingSet64 / 1MB)
        } catch {
            '{0},{1},GONE,,' -f $epoch, $id
        }
    }
    $rows | Out-File -Append -Encoding utf8 $procFile
    $next = $next.AddSeconds(1)
    $wait = ($next - (Get-Date)).TotalMilliseconds
    if ($wait -gt 0) { Start-Sleep -Milliseconds $wait }
}
if ($job) { Wait-Job $job -Timeout 15 | Out-Null; Remove-Job $job -Force }
