# Local speech model benchmark

`LocalSpeechBench` accepts a WAV/folder for one-off decoding or a UTF-8 TSV manifest with the header `language<TAB>path<TAB>reference`. Every clip passes through the production speech gate, silence trim, and level normalizer before recognition. Manifest output reports WER for most languages, CER for Japanese, Chinese, and Korean, per-language gate rejections, mean minimum RTF, language-ID reporting and accuracy, model load time, process RSS after load and processing, and median wall-clock latency for a six-second input.

## Prepare the temporary FLEURS set

The helper fetches eight unique 2–8 second utterances for each of `ja`, `en`, `zh`, `ko`, `es`, `de`, `fr`, `ru`, and `pt` from the pinned FLEURS test split. It selects utterances spread across the eligible test rows, streams each language archive without retaining it, and writes only the selected, channel-simulated WAVs outside the repository. Use a new output directory to re-fetch the pinned set:

```powershell
$data = Join-Path $env:TEMP 'chatglot-voice-bench-fleurs-rerun'
python tools/voice-bench/prepare_fleurs.py $data
python tools/voice-bench/fetch_models.py (Join-Path $data 'models')
```

FLEURS is CC BY 4.0. The script records the source revision, selected IDs, references, and durations in `source.json`. The Hugging Face row API currently exceeds its 300 MB Parquet scan limit for this split, so the script reads each source tar stream until the selected files are found; this can transfer several GiB on a fresh run. Only the 72 final WAVs, manifest, and metadata remain in the temp directory.

Each selected source WAV is encoded at 48 kHz mono with FFmpeg `libopus` using a 28 kbps constrained-VBR `voip` profile, decoded, and resampled to 16 kHz mono signed PCM16 WAV. This approximates the Simple Voice Chat Opus channel; it does not reproduce packet loss, jitter, game mixing, or microphone variation.

## Run the catalog

The runner waits until overall CPU use stays below 35% continuously for 30 seconds before each model/mode timing pass. Each wait gives up after 45 minutes; on timeout it stops and writes the model/mode and timeout to `results/run-status.txt`. Whisper Tiny, Base, and Small plus SenseVoice Small run with both language hints and automatic detection. Omnilingual and Parakeet have no hint option. Whisper Small, Omnilingual, and Parakeet use four threads; the other models use two.

```powershell
$data = Join-Path $env:TEMP 'chatglot-voice-bench-fleurs-rerun'
powershell.exe -NoProfile -ExecutionPolicy Bypass -File tools/voice-bench/run_bench.ps1 -DataDirectory $data
```

If a CPU wait times out, resume after the last completed model/mode label recorded in `results/run-status.txt`, for example `-ResumeAfter whisper-tiny-hint`.

Each input's WER/CER is scored even if the production gate rejects it (as an empty hypothesis), and the rejected count is printed separately per language. RTF is the mean of each accepted clip's fastest of three decodes, divided by its trimmed duration. The six-second latency is the median of three wall-clock decodes on a six-second English input assembled from accepted, normalized FLEURS audio; model loading is excluded. SenseVoice output tags are removed before scoring. Model installation/download time is excluded from model load time. On Windows, RSS is the Java process working set.

`fetch_models.py` reads pinned files and SHA-256 values from `LocalSpeechModelCatalog.java` and writes model weights under the selected temp directory. For a local Omnilingual directory, `config.json` distinguishes it from SenseVoice, which shares the same ONNX and token filenames; a directory that also contains a `joiner` graph is loaded as a NeMo transducer, as in the Parakeet package.
