param(
    [Parameter(Mandatory)][string]$OutputDirectory,
    [string]$ModelVolume
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$output = (New-Item -ItemType Directory -Force -Path $OutputDirectory).FullName
$stage = (New-Item -ItemType Directory -Path (Join-Path $output ('model-build-' + [guid]::NewGuid()))).FullName
$container = 'ontrack-model-pack-' + [guid]::NewGuid().ToString('N')
$volume = "$container-models"

function Docker([string[]]$Command) {
    $exe = Get-Command docker -CommandType Application -ErrorAction Stop | Select-Object -First 1
    & $exe.Source @Command
    if ($LASTEXITCODE -ne 0) { throw "Docker command failed with exit code $LASTEXITCODE" }
}

Push-Location $root
try {
    Docker -Command @('compose', '--profile', 'app', '-f', 'compose.yml', '-f', 'tools/offline-ai/compose.offline.yml', 'build', 'backend', 'frontend', 'fms')
    Docker -Command @('pull', 'postgres:17')
    Docker -Command @('pull', 'eclipse-mosquitto:2.0.22')
    if ($ModelVolume) {
        Docker -Command @('volume', 'inspect', '--format', '{{.Name}}', $ModelVolume)
        Docker -Command @('create', '--name', $container, '-v', "${ModelVolume}:/root/.ollama:ro", 'ollama/ollama:0.13.5')
        try {
            Docker -Command @('cp', "${container}:/root/.ollama/models", (Join-Path $stage 'models'))
        } finally {
            Docker -Command @('rm', $container) | Out-Null
        }
    } else {
        Docker -Command @('run', '-d', '--name', $container, '-v', "${volume}:/root/.ollama", 'ollama/ollama:0.13.5')
        try {
            Docker -Command @('exec', $container, 'ollama', 'pull', 'qwen3:4b')
            Docker -Command @('cp', "${container}:/root/.ollama/models", (Join-Path $stage 'models'))
        } finally {
            Docker -Command @('rm', '-f', $container) | Out-Null
            Docker -Command @('volume', 'rm', $volume) | Out-Null
        }
    }
    if (!(Test-Path -LiteralPath (Join-Path $stage 'models/manifests/registry.ollama.ai/library/qwen3/4b'))) {
        throw 'Expected qwen3:4b in the model archive'
    }
    Docker -Command @('build', '--tag', 'ontrack/ollama:qwen3-4b-offline', '--file', 'tools/offline-ai/Dockerfile', $stage)
    $archive = Join-Path $output 'ontrack-offline-images.tar'
    Docker -Command @('image', 'save', '-o', $archive, 'ontrack/backend:offline', 'ontrack/frontend:offline', 'ontrack/fms:offline', 'ontrack/ollama:qwen3-4b-offline', 'postgres:17', 'eclipse-mosquitto:2.0.22')
    Get-FileHash -Algorithm SHA256 -LiteralPath $archive | Format-Table Hash, Path
} finally {
    Pop-Location
}
