# Local speech model benchmark results

## Recommendation

Use **Omnilingual ASR CTC 300M** as the multilingual default. On this nine-language sample it had the lowest overall mean error among the tested general-purpose models (23.3% WER and 20.4% CER), supports 1,600+ languages, and stayed below real-time on the test CPU (mean minimum RTF 0.705). Its model files total about 328 MB; process working set was 430 MiB after load and 795 MiB after processing the full set.

For a **lighter, lower-latency** choice, use **Whisper Base** (about 161 MB, RTF 0.114, RSS 275/629 MiB after load/processing). It trades substantial accuracy for that speed: 42.6% WER and 34.0% CER. Whisper Tiny is smaller and faster still, but its 60.1% WER and 44.9% CER make it a poor general-purpose default.

For **East Asian voice chat**, use **SenseVoice Small** when the language is Japanese, Chinese, Korean, or English. Automatic mode scored 6.0% Japanese CER, 3.2% Chinese CER, 9.3% Korean CER, and 7.9% English WER at mean RTF 0.062 in the final run. It is very fast, but produced the wrong language and near-total errors on Spanish, German, French, Russian, and Portuguese. For a more accurate multilingual option, Omnilingual was stronger overall than Whisper Small in the mean rates, with 1.6–2× its RTF depending on hint mode.

## Test set and channel simulation

The test set contains eight unique 2–8 second utterances for each of `ja`, `en`, `zh`, `ko`, `es`, `de`, `fr`, `ru`, and `pt` (72 total). It comes from the **test** split of [Google FLEURS](https://huggingface.co/datasets/google/fleurs), pinned to revision [`70bb2e84b976b7e960aa89f1c648e09c59f894dd`](https://huggingface.co/datasets/google/fleurs/tree/70bb2e84b976b7e960aa89f1c648e09c59f894dd), licensed CC BY 4.0. Selection is deterministic: unique references in the 2–8 second range, spread across eligible test-row IDs. Selected source durations were 4.68–7.98 seconds.

The Hugging Face dataset-server rows API hit its 300 MB Parquet scan limit on these splits, so [prepare_fleurs.py](../tools/voice-bench/prepare_fleurs.py) reads the per-language test tar streams and retains only the selected clips. A fresh fetch streamed about 3.6 GiB from the nine archives; the 72 converted WAVs, manifest, and metadata stay under the system temp directory. Re-fetch and run instructions are in [voice-bench.md](voice-bench.md).

FFmpeg `libopus` encoded each source to 48 kHz mono Opus at 28 kbps constrained VBR with the `voip` application profile. The audio was decoded and resampled to 16 kHz mono signed PCM16 WAV. This covers the Opus codec and sample-rate path, but not packet loss, jitter, mixing, or microphone variation. Model files were SHA-256 checked against the catalog revisions and also kept outside the repository.

One source-level limitation affects English Whisper results: the eight English clips had PCM16 RMS levels of only 18–31 (below the local Whisper silence gate, equivalent to about 131 PCM16 units). The application returned empty transcripts for all eight, so the reported 100% English WER is the effective pipeline result on these FLEURS files and does not isolate the Whisper decoder's recognition quality at normal microphone gain. No loudness normalization was applied.

## Method

- Windows x64, Intel Core i5-13400F, CPU provider, `numThreads = 2`; the RTX 3060 was not used.
- Each supported language hint was passed per utterance. Whisper and SenseVoice were each run again with no hint; Omnilingual has no language-hint option.
- Every utterance was decoded three times. RTF is the mean of each utterance's minimum decode-time/audio-time ratio.
- CER is used for Japanese, Chinese, and Korean; WER for the other six languages. Text is NFKC-normalized and lowercased; Unicode punctuation is removed and whitespace is collapsed. CER also removes whitespace. Edit distance and reference-unit counts are summed within each language; the summary averages the nine language rates equally, split into a six-language WER mean and a three-language CER mean.
- SenseVoice tags are stripped from recognized text before scoring. Language-ID counts below are correct/reported; empty IDs are not included in the denominator.
- RSS is the Java process working set on Windows. “After processing” is sampled before model release and includes native model memory pages touched during decoding. Model load time excludes download and file installation.

## Error rates by language

Percentages are corpus CER/WER for the indicated language. The Whisper English cells are marked because the clips fell below the application's Whisper silence threshold.

| Model / run | ja CER | en WER | zh CER | ko CER | es WER | de WER | fr WER | ru WER | pt WER |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Whisper Tiny / hint | 70.2 | 100.0* | 39.6 | 24.9 | 18.9 | 54.3 | 99.3 | 57.0 | 31.1 |
| Whisper Tiny / auto | 70.2 | 100.0* | 39.6 | 24.9 | 18.9 | 58.3 | 99.3 | 57.0 | 31.1 |
| Whisper Base / hint | 58.1 | 100.0* | 32.1 | 11.8 | 7.4 | 26.8 | 59.0 | 40.9 | 21.7 |
| Whisper Base / auto | 58.1 | 100.0* | 32.1 | 11.8 | 7.4 | 30.7 | 59.0 | 40.9 | 22.6 |
| Whisper Small / hint | 50.2 | 100.0* | 11.2 | 8.4 | 3.3 | 19.7 | 34.5 | 24.7 | 7.5 |
| Whisper Small / auto | 50.2 | 100.0* | 11.2 | 8.4 | 3.3 | 19.7 | 34.5 | 24.7 | 7.5 |
| SenseVoice Small / hint | 6.0 | 8.6 | 3.7 | 9.3 | 95.9 | 107.9 | 99.3 | 100.0 | 98.1 |
| SenseVoice Small / auto | 6.0 | 7.9 | 3.2 | 9.3 | 95.9 | 107.9 | 99.3 | 100.0 | 98.1 |
| Omnilingual 300M / auto | 27.9 | 21.2 | 15.5 | 17.7 | 5.7 | 18.9 | 49.6 | 31.2 | 13.2 |

\* All eight English inputs were suppressed by the existing Whisper silence gate because of their unusually low recorded level.

### Mean error rates

These are equal-weight means of the six WER language rates and the three CER language rates, respectively. SenseVoice's WER mean includes five unsupported languages; its supported-language rates are shown separately above.

| Model / run | Mean WER | Mean CER |
|---|---:|---:|
| Whisper Tiny / hint | 60.1% | 44.9% |
| Whisper Tiny / auto | 60.8% | 44.9% |
| Whisper Base / hint | 42.6% | 34.0% |
| Whisper Base / auto | 43.4% | 34.0% |
| Whisper Small / hint | 31.6% | 23.3% |
| Whisper Small / auto | 31.6% | 23.3% |
| SenseVoice Small / hint | 85.0% | 6.4% |
| SenseVoice Small / auto | 84.9% | 6.2% |
| Omnilingual 300M / auto | 23.3% | 20.4% |

## Speed and memory

The model-size column is the catalog's approximate download size. RTF is mean per-utterance minimum across the 72 clips. RSS columns are MiB after model load / after processing all clips.

| Model / run | Model files | Load time | Mean minimum RTF | RSS after load / after processing |
|---|---:|---:|---:|---:|
| Whisper Tiny / hint | 104 MB | 0.91 s | 0.072 | 215 / 506 |
| Whisper Tiny / auto | 104 MB | 0.81 s | 0.070 | 216 / 499 |
| Whisper Base / hint | 161 MB | 1.00 s | 0.114 | 275 / 629 |
| Whisper Base / auto | 161 MB | 1.01 s | 0.117 | 276 / 618 |
| Whisper Small / hint | 375 MB | 1.82 s | 0.351 | 502 / 1,244 |
| Whisper Small / auto | 375 MB | 1.89 s | 0.447 | 503 / 1,116 |
| SenseVoice Small / hint | 240 MB | 1.46 s | 0.049 | 373 / 518 |
| SenseVoice Small / auto | 240 MB | 2.30 s | 0.062 | 372 / 519 |
| Omnilingual 300M / auto | 328 MB | 1.20 s | 0.705 | 430 / 795 |

## Language-ID results

Correct / non-empty reported language IDs among eight utterances. SenseVoice returns IDs as tags such as `<|ja|>`; the benchmark strips the tag wrapper before comparing. Omnilingual did not report a language ID.

| Model / run | ja | en | zh | ko | es | de | fr | ru | pt |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Whisper Tiny / hint | 5/5 | — | 8/8 | 8/8 | 8/8 | 8/8 | 8/8 | 7/7 | 8/8 |
| Whisper Tiny / auto | 5/5 | — | 8/8 | 8/8 | 8/8 | 7/8 | 8/8 | 7/7 | 8/8 |
| Whisper Base / hint | 5/5 | — | 8/8 | 8/8 | 8/8 | 8/8 | 8/8 | 7/7 | 8/8 |
| Whisper Base / auto | 5/5 | — | 8/8 | 8/8 | 8/8 | 7/8 | 8/8 | 7/7 | 7/8 |
| Whisper Small / hint | 5/5 | — | 8/8 | 8/8 | 8/8 | 8/8 | 8/8 | 7/7 | 8/8 |
| Whisper Small / auto | 5/5 | — | 8/8 | 8/8 | 8/8 | 8/8 | 8/8 | 7/7 | 8/8 |
| SenseVoice Small / hint | 8/8 | 8/8 | 8/8 | 8/8 | 0/8 | 0/8 | 0/8 | 0/8 | 0/8 |
| SenseVoice Small / auto | 8/8 | 8/8 | 8/8 | 8/8 | 0/8 | 0/8 | 0/8 | 0/8 | 0/8 |
| Omnilingual 300M / auto | — | — | — | — | — | — | — | — | — |

## Observations and limits

- SenseVoice's East Asian quality is strong, but on the five unsupported languages it often emitted Japanese or English text with an incorrect language ID. German WER exceeded 100% because insertions add errors beyond the reference word count.
- Omnilingual output was lowercase and unpunctuated in the inspected samples. Punctuation is removed during scoring, so the metrics do not penalize that difference.
- Whisper Small was much more accurate than Base in most languages, but used more memory and had roughly three times Base's RTF. Hint and auto error rates were identical on this sample for Small.
- Whisper Tiny and Base produced repeated or badly substituted phrases on some short clips; Tiny's French WER was 99.3%. The small sample is useful for choosing a default, not a broad quality guarantee.
- The Whisper English result should be rechecked with a normally recorded or gain-normalized English set before drawing conclusions about raw Whisper accuracy. The rates above still describe the current engine pipeline on these unnormalized FLEURS samples.

## Catalog metadata discrepancy

The pinned Whisper Tiny token file is 816,730 bytes and its SHA-256 matches the catalog, but the catalog currently specifies 816,830 bytes. The normal model installer rejects that file on size; the benchmark helper downloads catalog-listed files to temp storage and accepts the Tiny token file only when its pinned SHA-256 matches. No catalog or engine code was changed.
