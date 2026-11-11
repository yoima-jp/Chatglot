param(
    [Parameter(Mandatory = $true)]
    [string] $DataDirectory,
    [string] $ResumeAfter = ''
)

$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new()
$OutputEncoding = [System.Text.UTF8Encoding]::new()

$ErrorActionPreference = 'Stop'
$repoDirectory = (Resolve-Path (Join-Path $PSScriptRoot '../..')).Path
$data = (Resolve-Path $DataDirectory).Path
$manifest = Join-Path $data 'manifest.tsv'
$results = Join-Path $data 'results'
$statusPath = Join-Path $results 'run-status.txt'
New-Item -ItemType Directory -Force $results | Out-Null

function Wait-ForLowCpu([string] $label) {
    $deadline = [DateTimeOffset]::Now.AddMinutes(45)
    $lowSince = $null
    Write-Host "Waiting for CPU below 35% for 30 seconds before $label (45 minute limit)."
    while ([DateTimeOffset]::Now -lt $deadline) {
        $cpu = (Get-Counter -Counter '\Processor(_Total)\% Processor Time' -SampleInterval 1 -MaxSamples 1).CounterSamples[0].CookedValue
        if ($cpu -lt 35.0) {
            if ($null -eq $lowSince) {
                $lowSince = [DateTimeOffset]::Now
            }
            $quietSeconds = ([DateTimeOffset]::Now - $lowSince).TotalSeconds
            if ($quietSeconds -ge 30.0) {
                Write-Host ('CPU {0:N1}% for {1:N0} seconds; starting {2}.' -f $cpu, $quietSeconds, $label)
                return $true
            }
        } else {
            if ($null -ne $lowSince) {
                Write-Host ('CPU rose to {0:N1}%; restarting the 30 second window.' -f $cpu)
            }
            $lowSince = $null
        }
    }
    return $false
}

$runs = @(
    @{ Model = 'whisper-tiny'; Mode = 'hint'; Threads = 2 },
    @{ Model = 'whisper-tiny'; Mode = 'auto'; Threads = 2 },
    @{ Model = 'whisper-base'; Mode = 'hint'; Threads = 2 },
    @{ Model = 'whisper-base'; Mode = 'auto'; Threads = 2 },
    @{ Model = 'whisper-small'; Mode = 'hint'; Threads = 4 },
    @{ Model = 'whisper-small'; Mode = 'auto'; Threads = 4 },
    @{ Model = 'sense-voice-small'; Mode = 'hint'; Threads = 2 },
    @{ Model = 'sense-voice-small'; Mode = 'auto'; Threads = 2 },
    @{ Model = 'omnilingual-300m'; Mode = 'auto'; Threads = 4 },
    @{ Model = 'parakeet-tdt-0.6b-v3'; Mode = 'auto'; Threads = 4 }
)

if ([string]::IsNullOrWhiteSpace($ResumeAfter)) {
    [System.IO.File]::WriteAllText($statusPath, '', [System.Text.UTF8Encoding]::new())
} else {
    $resumeIndex = -1
    for ($index = 0; $index -lt $runs.Count; $index++) {
        if ("$($runs[$index].Model)-$($runs[$index].Mode)" -eq $ResumeAfter) {
            $resumeIndex = $index
            break
        }
    }
    if ($resumeIndex -lt 0) {
        throw "Unknown ResumeAfter label: $ResumeAfter"
    }
    $passedLabels = for ($index = 0; $index -le $resumeIndex; $index++) {
        "PASS`t$($runs[$index].Model)-$($runs[$index].Mode)"
    }
    [System.IO.File]::WriteAllText(
        $statusPath,
        ($passedLabels -join [Environment]::NewLine) + [Environment]::NewLine,
        [System.Text.UTF8Encoding]::new()
    )
    if ($resumeIndex + 1 -ge $runs.Count) {
        $runs = @()
    } else {
        $runs = @($runs[($resumeIndex + 1)..($runs.Count - 1)])
    }
}

Push-Location $repoDirectory
try {
    foreach ($run in $runs) {
        $label = "$($run.Model)-$($run.Mode)"
        if (-not (Wait-ForLowCpu $label)) {
            $message = "CPU_WAIT_TIMEOUT`t$label`t45 minutes without CPU below 35% continuously for 30 seconds"
            [System.IO.File]::AppendAllText($statusPath, $message + [Environment]::NewLine, [System.Text.UTF8Encoding]::new())
            Write-Error $message
            exit 2
        }

        $modelDirectory = Join-Path $data ("models\" + $run.Model)
        $resultFile = Join-Path $results "$label.tsv"
        $logFile = Join-Path $results "$label.log"
        $arguments = "`"$modelDirectory`" `"$manifest`" $($run.Mode) 3 $($run.Threads) `"$resultFile`""
        Write-Host "Running $label with numThreads=$($run.Threads)."
        $previousErrorActionPreference = $ErrorActionPreference
        try {
            # Java's startup warning is written to stderr; keep it in the log without aborting the run.
            $ErrorActionPreference = 'Continue'
            & .\gradlew.bat :common:voiceBench --no-daemon "--args=$arguments" 2>&1 | Tee-Object -FilePath $logFile
            $exitCode = $LASTEXITCODE
        } finally {
            $ErrorActionPreference = $previousErrorActionPreference
        }
        if ($exitCode -ne 0) {
            throw "Benchmark failed: $label (exit code $exitCode)"
        }
        [System.IO.File]::AppendAllText($statusPath, "PASS`t$label" + [Environment]::NewLine, [System.Text.UTF8Encoding]::new())
    }
    [System.IO.File]::AppendAllText($statusPath, "COMPLETE`tAll model/mode passes finished" + [Environment]::NewLine, [System.Text.UTF8Encoding]::new())
} finally {
    Pop-Location
}
