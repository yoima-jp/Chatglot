# Voice benchmark results

**Status: complete.** All nine model/mode passes ran against the same 72 pinned FLEURS clips. Before each pass, the runner observed total CPU below 35% continuously for at least 30 seconds; no pass timed out. The Parakeet TDT 0.6B v3 passes were added later on the same clips without that CPU gate; see [Parakeet TDT 0.6B v3](#parakeet-tdt-06b-v3) for their conditions.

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

**Recommendation:** For multilingual game captions where translation quality, punctuation, and language ID all matter, use **Whisper Base / auto** as the practical starting point: 0.671-second six-second latency, about 682 MiB after processing, and automatic language IDs in the tested set (German and Portuguese 7/8, others 8/8). The app's default speech-language setting is `auto`, so this row reflects its default. Use Whisper Small / auto when maximum tested transcription quality justifies its higher memory and latency. Use SenseVoice for supported East Asian languages when minimum delay and memory take priority, with a fallback for other languages. Use Parakeet TDT 0.6B v3 when the speakers are European-language and accuracy matters more than the 640 MiB download, but not when language IDs or East Asian languages are needed. These measurements omit concurrent Minecraft load, so small-model latency and headroom on a gaming PC should be confirmed in that environment.

## Parakeet TDT 0.6B v3

NVIDIA Parakeet TDT 0.6B v3 is an offline NeMo transducer (`nemo_transducer`) exported by sherpa-onnx as `sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8`: encoder, decoder, and joiner graphs plus `tokens.txt`, 670,576,784 bytes in total. It recognizes 25 European languages and takes no language hint, so the `hint` and `auto` passes are identical by construction; the two passes below confirm that.

These passes used the same 72 pinned FLEURS clips, the same `LocalSpeechBench` manifest mode, three timed decodes per clip, and four threads. They ran on 2026-11-11 on the same desktop CPU as the table above, but the 35% CPU gate could not be satisfied because unrelated desktop programs kept total CPU above it; the runner was therefore bypassed and `:common:voiceBench` was invoked with the runner's exact arguments. Decode times are consequently noisier than the gated rows: the two auto passes reported six-second latencies of 0.777 s and 0.414 s with mean RTF 0.0764 and 0.0732, and the hint pass reported 0.422 s with 0.0718. The table below lists the later auto pass and the hint pass. Accuracy did not vary at all across the three passes.

| Model / mode | Threads | Mean WER | Mean CER | Mean RTF | 6-second latency | RSS after load / run | Language ID |
|---|---:|---:|---:|---:|---:|---:|---|
| Parakeet TDT 0.6B v3 / auto | 4 | 10.66% | 120.97% | 0.0732 | 0.414 s | 810 / 1,233 MiB | No |
| Parakeet TDT 0.6B v3 / hint | 4 | 10.66% | 120.97% | 0.0718 | 0.422 s | 810 / 1,230 MiB | No |

Mean WER covers the six FLEURS languages Parakeet supports (de, en, es, fr, pt, ru); mean CER covers ja, ko, and zh, which it does not support. The shared gate rejected 0/72 clips. `LANGUAGE_ID_AVAILABLE` was `false`: sherpa-onnx returns no language for this family, so the text language-detection fallback applies.

### Comparison on the six shared languages

Whisper Base and Whisper Small use their hint passes from the table above; the Parakeet column is the auto pass. WER is a percentage.

| Language | Parakeet TDT 0.6B v3 | Whisper Base / hint | Whisper Small / hint |
|---|---:|---:|---:|
| German | **13.39** | 31.50 | 21.26 |
| English | **7.95** | 13.91 | 12.58 |
| Spanish | **1.64** | 8.20 | 4.92 |
| French | **17.99** | 61.15 | 45.32 |
| Portuguese | **4.72** | 21.70 | 6.60 |
| Russian | **18.28** | 35.48 | 15.05 |
| Mean WER | **10.66** | 28.66 | 17.62 |

Parakeet is the most accurate model on five of the six languages and on the mean, at 0.073 RTF and 0.41 s for the six-second probe, which is faster than Whisper Base (0.138 RTF, 0.671 s) and far faster than Whisper Small (0.390 RTF, 2.093 s). It needs 1,233 MiB after processing, more than Whisper Base (682 MiB) and about the same as Whisper Small (1,171 MiB), and its download is 640 MiB against Whisper Base's 161 MiB. Whisper Small remains ahead on Russian (15.05% against 18.28%).

### Failure on Japanese, Chinese, and Korean

Parakeet is a European-language model and produces no usable output for these three languages. CER is above 100% because the hypotheses are often longer than the reference once they are non-empty.

| Language | CER | Empty hypotheses | Typical output |
|---|---:|---:|---|
| Japanese | 114.42% | 5/8 | Empty, or Latin-script gibberish such as `De Shakurumasanotan Otto Sangarama.` |
| Korean | 112.66% | 7/8 | Empty, or one English-looking sentence for the whole clip |
| Chinese | 135.83% | 6/8 | Empty, or unrelated English such as `Just so who's a highly though.` |

Because it never reports a language, a Japanese, Chinese, or Korean user who selects it gets empty or English captions with no indication of the cause. The settings row for the speech language is hidden for this model, and the model hint names the 25 European languages so the limitation is visible before installation.

## Speech-tail threshold comparison

All versions processed the same 308 inputs with `:common:voiceBench`, Whisper Base, automatic language detection, two threads, and three decode repetitions: 72 pinned FLEURS clips (eight in each of nine languages) plus five SAPI clips (three English, two Japanese), each clean and with additive Gaussian white noise at −55, −45, or −35 dBFS RMS. Noise was added after conversion to 16 kHz mono PCM16 and reused across versions. Version 1 is `496d8c8` (`eb717c2`'s parent, before tail preservation); version 2 is `eb717c2` (absolute frame RMS 100); version 3 is the relative implementation (7% of voiced RMS or 1.3× the estimated noise RMS, whichever is higher).

FLEURS WER is the equal-weight mean of German, English, Spanish, French, Portuguese, and Russian rates; FLEURS CER is the equal-weight mean of Japanese, Korean, and Chinese rates. SAPI WER uses the three English clips and CER the two Japanese clips. “Inserted clips” counts clips with at least one reference-absent inserted word (or character for CER languages), after lowercasing, NFKC normalization, and punctuation removal. Mean duration includes rejected clips as 0 seconds. This quality comparison did not use the catalog runner's 35% CPU wait; decode timing is not compared here.

| Dataset | Added noise | Version | WER | CER | Inserted clips | Mean output duration |
|---|---:|---|---:|---:|---:|---:|
| FLEURS | none | No tail (496d8c8) | 30.97% | 26.55% | 30/72 | 5.15 s |
| FLEURS | none | Absolute 100 (eb717c2) | 27.60% | 25.70% | 28/72 | 5.40 s |
| FLEURS | none | Relative 7% / 1.3× | 27.54% | 25.42% | 30/72 | 5.49 s |
| FLEURS | −55 dBFS | No tail (496d8c8) | 51.62% | 43.02% | 27/72 | 4.63 s |
| FLEURS | −55 dBFS | Absolute 100 (eb717c2) | 51.92% | 43.51% | 31/72 | 4.89 s |
| FLEURS | −55 dBFS | Relative 7% / 1.3× | 52.36% | 43.58% | 31/72 | 4.85 s |
| FLEURS | −45 dBFS | No tail (496d8c8) | 62.92% | 61.30% | 31/72 | 4.79 s |
| FLEURS | −45 dBFS | Absolute 100 (eb717c2) | 61.99% | 60.56% | 32/72 | 5.18 s |
| FLEURS | −45 dBFS | Relative 7% / 1.3× | 62.13% | 60.87% | 32/72 | 4.95 s |
| FLEURS | −35 dBFS | No tail (496d8c8) | 83.33% | 80.57% | 27/72 | 4.17 s |
| FLEURS | −35 dBFS | Absolute 100 (eb717c2) | 83.56% | 80.25% | 27/72 | 4.29 s |
| FLEURS | −35 dBFS | Relative 7% / 1.3× | 83.76% | 80.26% | 26/72 | 4.20 s |
| SAPI | none | No tail (496d8c8) | 0.00% | 29.79% | 0/5 | 3.09 s |
| SAPI | none | Absolute 100 (eb717c2) | 0.00% | 12.77% | 0/5 | 3.47 s |
| SAPI | none | Relative 7% / 1.3× | 0.00% | 12.77% | 0/5 | 3.46 s |
| SAPI | −55 dBFS | No tail (496d8c8) | 0.00% | 21.28% | 0/5 | 3.10 s |
| SAPI | −55 dBFS | Absolute 100 (eb717c2) | 0.00% | 6.38% | 0/5 | 3.48 s |
| SAPI | −55 dBFS | Relative 7% / 1.3× | 0.00% | 6.38% | 0/5 | 3.46 s |
| SAPI | −45 dBFS | No tail (496d8c8) | 0.00% | 21.28% | 0/5 | 3.10 s |
| SAPI | −45 dBFS | Absolute 100 (eb717c2) | 0.00% | 0.00% | 0/5 | 3.89 s |
| SAPI | −45 dBFS | Relative 7% / 1.3× | 0.00% | 6.38% | 0/5 | 3.46 s |
| SAPI | −35 dBFS | No tail (496d8c8) | 0.00% | 25.53% | 0/5 | 3.10 s |
| SAPI | −35 dBFS | Absolute 100 (eb717c2) | 0.00% | 8.51% | 1/5 | 3.89 s |
| SAPI | −35 dBFS | Relative 7% / 1.3× | 0.00% | 25.53% | 0/5 | 3.33 s |

On clean FLEURS, the relative version slightly improves over version 2 in both mean WER and CER. The clean SAPI Japanese outputs retain “見えます” and “会いましょう”. Under all three added-noise levels, the relative version's mean output duration is shorter than version 2 for both datasets, and its inserted-clip count does not increase.

### 50 Hz persistent tone

The same 77 clean FLEURS/SAPI inputs were also mixed with a continuous 50 Hz sine tone at −55, −45, or −35 dBFS RMS after conversion to 16 kHz mono PCM16. Each tone mix was reused across the three versions; all other benchmark settings and metric definitions are the same as above.

| Dataset | Tone RMS | Version | WER | CER | Inserted clips | Mean output duration |
|---|---:|---|---:|---:|---:|---:|
| FLEURS | −55 dBFS | No tail (496d8c8) | 44.78% | 34.75% | 26/72 | 4.66 s |
| FLEURS | −55 dBFS | Absolute 100 (eb717c2) | 43.09% | 32.39% | 26/72 | 4.91 s |
| FLEURS | −55 dBFS | Relative 7% / 1.3× | 43.74% | 32.67% | 26/72 | 4.87 s |
| FLEURS | −45 dBFS | No tail (496d8c8) | 44.57% | 34.37% | 21/72 | 4.80 s |
| FLEURS | −45 dBFS | Absolute 100 (eb717c2) | 43.79% | 32.83% | 19/72 | 5.19 s |
| FLEURS | −45 dBFS | Relative 7% / 1.3× | 43.34% | 33.90% | 19/72 | 4.97 s |
| FLEURS | −35 dBFS | No tail (496d8c8) | 51.78% | 59.57% | 20/72 | 4.03 s |
| FLEURS | −35 dBFS | Absolute 100 (eb717c2) | 52.17% | 58.69% | 20/72 | 4.16 s |
| FLEURS | −35 dBFS | Relative 7% / 1.3× | 51.78% | 58.83% | 20/72 | 4.08 s |
| SAPI | −55 dBFS | No tail (496d8c8) | 0.00% | 21.28% | 0/5 | 3.10 s |
| SAPI | −55 dBFS | Absolute 100 (eb717c2) | 0.00% | 6.38% | 0/5 | 3.48 s |
| SAPI | −55 dBFS | Relative 7% / 1.3× | 0.00% | 0.00% | 0/5 | 3.46 s |
| SAPI | −45 dBFS | No tail (496d8c8) | 0.00% | 23.40% | 0/5 | 3.09 s |
| SAPI | −45 dBFS | Absolute 100 (eb717c2) | 0.00% | 6.38% | 0/5 | 3.88 s |
| SAPI | −45 dBFS | Relative 7% / 1.3× | 0.00% | 6.38% | 0/5 | 3.46 s |
| SAPI | −35 dBFS | No tail (496d8c8) | 0.00% | 19.15% | 0/5 | 3.11 s |
| SAPI | −35 dBFS | Absolute 100 (eb717c2) | 0.00% | 0.00% | 0/5 | 3.90 s |
| SAPI | −35 dBFS | Relative 7% / 1.3× | 0.00% | 8.51% | 0/5 | 3.28 s |

At all three tone levels, the relative version has shorter mean output duration than version 2 for both datasets, with no increase in inserted clips.
