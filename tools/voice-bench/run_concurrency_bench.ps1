param(
    [Parameter(Mandatory = $true)]
    [string] $DataDirectory,
    [string] $ModelsDirectory = (Join-Path $env:TEMP 'chatglot-whisper'),
    [int] $UtterancesPerSpeaker = 3,
    [string] $Only = ''
)

$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new()
$OutputEncoding = [System.Text.UTF8Encoding]::new()

$ErrorActionPreference = 'Stop'
$repoDirectory = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$data = (Resolve-Path $DataDirectory).Path
$manifest = Join-Path $data 'manifest.tsv'
$results = Join-Path $data 'results'
New-Item -ItemType Directory -Force $results | Out-Null

$models = @('sense-voice-small', 'whisper-base', 'whisper-small')
if (-not [string]::IsNullOrWhiteSpace($Only)) {
    $models = @($Only)
}

Push-Location $repoDirectory
try {
    foreach ($model in $models) {
        $modelDirectory = Join-Path $ModelsDirectory $model
        if (-not (Test-Path $modelDirectory)) {
            throw "Model directory not found: $modelDirectory (run tools/voice-bench/fetch_models.py first)"
        }
        $resultFile = Join-Path $results "$model.tsv"
        $logFile = Join-Path $results "$model.log"
        $arguments = "concurrency `"$modelDirectory`" `"$manifest`" $UtterancesPerSpeaker `"$resultFile`""
        Write-Host "Running $model with $UtterancesPerSpeaker utterances per speaker."
        $previousErrorActionPreference = $ErrorActionPreference
        try {
            # Java's native-access warning is written to stderr; keep it in the log without aborting the run.
            $ErrorActionPreference = 'Continue'
            & .\gradlew.bat :common:voiceBench --no-daemon "--args=$arguments" 2>&1 | Tee-Object -FilePath $logFile
            $exitCode = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = $previousErrorActionPreference
        }
        if ($exitCode -ne 0) {
            throw "Benchmark failed: $model (exit code $exitCode)"
        }
    }
} finally {
    Pop-Location
}
