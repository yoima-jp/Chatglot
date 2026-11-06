param(
    [string]$OutputDirectory = 'C:\lw\_artifacts\chatglot-voice\multiplayer\audio'
)

$ErrorActionPreference = 'Stop'
$InputEncoding = [Console]::InputEncoding = [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
$OutputEncoding = [Console]::OutputEncoding

Add-Type -AssemblyName System.Speech
New-Item -ItemType Directory -Path $OutputDirectory -Force | Out-Null
$synthesizer = [System.Speech.Synthesis.SpeechSynthesizer]::new()

try {
    $voices = @($synthesizer.GetInstalledVoices() | Where-Object Enabled | ForEach-Object VoiceInfo)
    $englishVoice = $voices | Where-Object { $_.Culture.Name -like 'en-*' } | Select-Object -First 1
    $japaneseVoice = $voices | Where-Object { $_.Culture.Name -like 'ja-*' } | Select-Object -First 1
    if ($null -eq $englishVoice) {
        throw 'No enabled English SAPI voice is installed.'
    }

    $format = [System.Speech.AudioFormat.SpeechAudioFormatInfo]::new(
        48000,
        [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen,
        [System.Speech.AudioFormat.AudioChannel]::Mono
    )
    $synthesizer.Rate = 0

    $fixtures = @(
        [PSCustomObject]@{ Name = 'sapi-en-01.wav'; Voice = $englishVoice.Name; Text = 'Hello, this is a live voice caption test.' },
        [PSCustomObject]@{ Name = 'sapi-en-02.wav'; Voice = $englishVoice.Name; Text = 'The green train arrives at the station just before noon.' },
        [PSCustomObject]@{ Name = 'sapi-en-03.wav'; Voice = $englishVoice.Name; Text = 'Please leave the silver lantern beside the old stone bridge.' }
    )
    if ($null -ne $japaneseVoice) {
        $fixtures += @(
            [PSCustomObject]@{ Name = 'sapi-ja-01.wav'; Voice = $japaneseVoice.Name; Text = '今日は空がよく晴れていて、遠くの山まできれいに見えます。' },
            [PSCustomObject]@{ Name = 'sapi-ja-02.wav'; Voice = $japaneseVoice.Name; Text = '明日の午後、駅前の小さなカフェで会いましょう。' }
        )
    }

    foreach ($fixture in $fixtures) {
        $destination = Join-Path $OutputDirectory $fixture.Name
        $synthesizer.SelectVoice($fixture.Voice)
        $synthesizer.SetOutputToWaveFile($destination, $format)
        $synthesizer.Speak($fixture.Text)
        $synthesizer.SetOutputToNull()
        Write-Output "$($fixture.Name)`t$($fixture.Voice)`t$($fixture.Text)"
    }

    if ($null -eq $japaneseVoice) {
        Write-Output 'Japanese SAPI voice unavailable; FLEURS Japanese clips can still be used.'
    }
} finally {
    $synthesizer.Dispose()
}
