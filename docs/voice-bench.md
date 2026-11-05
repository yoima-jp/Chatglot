# Local speech model benchmark

`LocalSpeechBench` accepts either a WAV/folder for a one-off decode or a UTF-8 TSV manifest with the header `language<TAB>path<TAB>reference`. Manifest mode reports corpus CER for Japanese, Chinese, and Korean, WER for other languages, per-language RTF, language-ID accuracy when the recognizer returns an ID, model load time, and process RSS after load. SenseVoice output tags are removed before scoring.

## Prepare the temporary FLEURS set

The helper fetches eight unique 2–8 second utterances for each of `ja`, `en`, `zh`, `ko`, `es`, `de`, `fr`, `ru`, and `pt` from the pinned FLEURS test split. It selects utterances spread across the eligible test rows, streams each language archive without retaining it, and writes only the selected, channel-simulated WAVs outside the repository.

```powershell
$data = Join-Path $env:TEMP 'chatglot-voice-bench-fleurs'
python tools/voice-bench/prepare_fleurs.py $data
python tools/voice-bench/fetch_models.py (Join-Path $data 'models')
```

FLEURS is CC BY 4.0. The script records the source revision, selected IDs, references, and durations in `source.json`. The Hugging Face row API currently exceeds its 300 MB Parquet scan limit for this split, so the script reads each source tar stream until the selected files are found; this can transfer several GiB on a fresh run. Only the 72 final WAVs, manifest, and metadata remain in the temp directory.

Each selected source WAV is encoded at 48 kHz mono with FFmpeg `libopus` using a 28 kbps constrained-VBR `voip` profile, decoded, and resampled to 16 kHz mono signed PCM16 WAV. This approximates the Simple Voice Chat Opus channel; it does not reproduce packet loss, jitter, game mixing, or microphone variation.

## Run the catalog

Manifest mode defaults to three repeats and two threads. Run both hint and automatic detection for Whisper and SenseVoice; Omnilingual has no language-hint option and is run once:

```powershell
$data = Join-Path $env:TEMP 'chatglot-voice-bench-fleurs'
$results = Join-Path $data 'results'
New-Item -ItemType Directory -Force $results | Out-Null
$runs = @(
    @('whisper-tiny', 'hint'), @('whisper-tiny', 'auto'),
    @('whisper-base', 'hint'), @('whisper-base', 'auto'),
    @('whisper-small', 'hint'), @('whisper-small', 'auto'),
    @('sense-voice-small', 'hint'), @('sense-voice-small', 'auto'),
    @('omnilingual-300m', 'auto')
)
foreach ($run in $runs) {
    $model = $run[0]
    $mode = $run[1]
    $modelDir = Join-Path $data ("models\" + $model)
    $output = Join-Path $results "$model-$mode.tsv"
    $arguments = "`"$modelDir`" `"$data\manifest.tsv`" $mode 3 2 `"$output`""
    .\gradlew.bat :common:voiceBench --no-daemon "--args=$arguments"
    if ($LASTEXITCODE -ne 0) { throw "Benchmark failed: $model $mode" }
}
```

SenseVoice accepts hints only for Chinese, English, Japanese, and Korean; other hint-mode entries therefore use its automatic language selection. The `auto` run omits hints for every utterance. Timing is the minimum of three decodes per utterance, and the summary reports the mean of those per-utterance minimum RTFs. Windows RSS uses the Java process working set; Linux reads `/proc/self/status`. Model installation/download time is excluded from model load time.

`fetch_models.py` reads the pinned files and SHA-256 values from `LocalSpeechModelCatalog.java`. It is used here because the catalog's Whisper Tiny token-file size is 100 bytes larger than the actual pinned file; the file's SHA-256 still matches. Model weights remain in the temporary directory. For a local Omnilingual directory, the benchmark uses `config.json` to distinguish it from SenseVoice, which shares the same ONNX and token filenames.
