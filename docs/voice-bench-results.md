# Voice benchmark results

**Status: complete.** All nine model/mode passes ran against the same 72 pinned FLEURS clips. Before each pass, the runner observed total CPU below 35% continuously for at least 30 seconds; no pass timed out.

## Dataset and measurement method

On 2026-11-05, `tools/voice-bench/prepare_fleurs.py` re-fetched `google/fleurs` test revision `70bb2e84b976b7e960aa89f1c648e09c59f894dd`, using eight clips for each of Japanese, English, Chinese, Korean, Spanish, German, French, Russian, and Portuguese. Audio and SHA-256-verified models stayed in the system temporary directory.

`LocalSpeechBench` used the production shared gate, trim, and normalizer. The gate rejected **0/72** clips (0/8 in every language). Each pass used three timed decodes per clip. WER is the equal-weight mean of six space-delimited-language rates; CER is the equal-weight mean of the Japanese, Korean, and Chinese rates. RTF is the mean across all accepted clips of each clip's fastest timed decode divided by trimmed clip duration. Six-second latency is the median of three wall-clock decodes on the normalized six-second English input, excluding model load. RSS is process working set after load / after full processing including the latency call. CPU gating applies before each timed model pass, not while Minecraft is running.

## Per-model results

| Model / mode | Threads | Mean WER | Mean CER | Mean RTF | 6-second latency | RSS after load / run | Language ID |
|---|---:|---:|---:|---:|---:|---:|---|
| Whisper Tiny / hint | 2 | 39.36% | 39.81% | 0.0803 | 0.476 s | 216 / 563 MiB | Yes; 8/8 per language |
| Whisper Tiny / auto | 2 | 39.49% | 39.81% | 0.1051 | 0.815 s | 215 / 557 MiB | Yes; German 7/8, others 8/8 |
| Whisper Base / hint | 2 | 28.66% | 26.17% | 0.1347 | 0.649 s | 276 / 692 MiB | Yes; 8/8 per language |
| Whisper Base / auto | 2 | 29.10% | 26.17% | 0.1384 | 0.671 s | 276 / 682 MiB | Yes; German and Portuguese 7/8, others 8/8 |
| Whisper Small / hint | 4 | 17.62% | 21.19% | 0.3685 | 1.984 s | 503 / 1298 MiB | Yes; 8/8 per language |
| Whisper Small / auto | 4 | 17.62% | 21.19% | 0.3895 | 2.093 s | 504 / 1171 MiB | Yes; 8/8 per language |
| SenseVoice Small / hint | 2 | 85.37% | 7.79% | 0.0499 | 0.295 s | 375 / 577 MiB | Yes; 8/8 on ja/en/ko/zh, 0/8 elsewhere |
| SenseVoice Small / auto | 2 | 85.48% | 7.63% | 0.0476 | 0.283 s | 375 / 578 MiB | Yes; 8/8 on ja/en/ko/zh, 0/8 elsewhere |
| Omnilingual 300M / auto | 4 | 27.41% | 22.06% | 0.4237 | 2.561 s | 430 / 844 MiB | No |

The English clips at RMS 18–31 were retained by the shared gate and normalized before recognition. The FLEURS run therefore did not reproduce the prior Whisper suppression issue.

## Per-language error rates

WER and CER are percentages. The lower value within each language is bolded; WER and CER are only compared within their respective language. Abbreviations: `T` Whisper Tiny, `B` Whisper Base, `S` Whisper Small, `V` SenseVoice Small, `O` Omnilingual 300M; `h` hint and `a` auto.

| Language / metric | Th | Ta | Bh | Ba | Sh | Sa | Vh | Va | Oa |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| German WER | 51.18 | 51.97 | 31.50 | 32.28 | **21.26** | **21.26** | 107.87 | 107.87 | 24.41 |
| English WER | 14.57 | 14.57 | 13.91 | 13.91 | **12.58** | **12.58** | **8.61** | 9.27 | 21.85 |
| Spanish WER | 14.75 | 14.75 | 8.20 | 8.20 | **4.92** | **4.92** | 98.36 | 98.36 | 9.84 |
| French WER | 82.73 | 82.73 | 61.15 | 61.15 | **45.32** | **45.32** | 99.28 | 99.28 | 54.68 |
| Portuguese WER | 24.53 | 24.53 | 21.70 | 23.58 | **6.60** | **6.60** | 98.11 | 98.11 | 16.04 |
| Russian WER | 48.39 | 48.39 | 35.48 | 35.48 | **15.05** | **15.05** | 100.00 | 100.00 | 37.63 |
| Japanese CER | 50.70 | 50.70 | 34.42 | 34.42 | 20.93 | 20.93 | 9.30 | 8.84 | **29.77** |
| Korean CER | 24.89 | 24.89 | 13.08 | 13.08 | **10.55** | **10.55** | 11.39 | 11.39 | 19.83 |
| Chinese CER | 43.85 | 43.85 | 31.02 | 31.02 | 32.09 | 32.09 | **2.67** | **2.67** | 16.58 |

Whisper Small has the lowest mean WER and strong results in every WER language, but requires about 1.2–1.3 GiB after processing and takes about 2 seconds for the six-second probe. Whisper Base is a quicker, lower-memory compromise, but French remains weak. SenseVoice is extremely fast and strong on Chinese, Japanese, Korean, and English; its unsupported European-language outputs are effectively unusable. Omnilingual covers this set and has competitive WER, but its six-second latency (2.561 s) and 0.4237 RTF leave little real-time headroom, and it provides no language ID. Whisper provides punctuation and language ID, both useful to translation; SenseVoice provides language IDs in its supported languages. Punctuation is not scored by FLEURS WER/CER.

**Recommendation:** For multilingual game captions where translation quality, punctuation, and language ID all matter, use **Whisper Base / auto** as the practical starting point: 0.671-second six-second latency, about 682 MiB after processing, and automatic language IDs in the tested set (German and Portuguese 7/8, others 8/8). The app's default speech-language setting is `auto`, so this row reflects its default. Use Whisper Small / auto when maximum tested transcription quality justifies its higher memory and latency. Use SenseVoice for supported East Asian languages when minimum delay and memory take priority, with a fallback for other languages. These measurements omit concurrent Minecraft load, so small-model latency and headroom on a gaming PC should be confirmed in that environment.
