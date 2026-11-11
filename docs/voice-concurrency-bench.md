# Local speech concurrency benchmark

**Status: complete.** Three models were measured with one, three, five, and ten simultaneous speakers. Every number below was
produced by `LocalSpeechConcurrencyBench` (invoked as `:common:voiceBench --args="concurrency …"`) against the same pinned FLEURS
clips, on one machine, with no other workload running.

These measurements were taken **without Minecraft running**. In real use the game, its render thread, and the JVM's garbage
collector compete for the same cores, so expect lower throughput, higher tail latency, and more deadline misses than shown here.
The 8 s deadline figures are an upper bound on what a player would see.

## Machine

| Property | Value |
|---|---|
| CPU | 13th Gen Intel Core i5-13400F (6 performance + 4 efficiency cores) |
| Physical cores | 10 |
| Logical processors | 16 |
| Memory | 32 GiB |
| OS | Windows, OpenJDK 25, sherpa-onnx 2.0.1 (CPU provider) |

## Method

**Input.** `tools/voice-bench/prepare_fleurs.py` produced 72 clips (eight each in Japanese, English, Chinese, Korean, Spanish,
German, French, Russian, Portuguese), 2–8 s long, 16 kHz mono PCM16, Opus-round-tripped. Every clip passes the production gate,
trim, and level normaliser (`SpeechAudioProcessor`) before it is used, so the bench feeds the recogniser exactly what the mod
feeds it. A second, short set is cut from the same gated clips to 1.2, 1.5, or 1.8 s, which gives the burst pattern its
short utterances.

**Models.** Whisper Base, Whisper Small, and SenseVoice Small, fetched by `tools/voice-bench/fetch_models.py` into
`%TEMP%\chatglot-whisper`. Omnilingual 300M was not measured: its CTC implementation disables batching, so the batch comparison
below does not apply to it, and `docs/voice-bench-results.md` already shows it has the least real-time headroom of the four.

**Speakers.** N = 1, 3, 5, 10 speakers each submit three utterances. A speaker waits for the utterance's own duration and submits
at that instant, which is its speech end, then waits the gap before starting its next utterance. Three traffic patterns:

| Pattern | Utterance length | Gap before the next utterance |
|---|---|---|
| `bursts` | 1.2 / 1.5 / 1.8 s | 0.6 s, with a 3.0 s pause after every third utterance |
| `continuous` | 2–8 s | 0.15 s |
| `mixed` | alternating short and full | 1.0 s |

A fourth pattern, `backlog`, runs at ten speakers only: every speaker submits all three utterances immediately, with no speech
time. It measures decode **capacity** rather than the offered load, and it is excluded from the per-configuration aggregates.

**Configurations.** One `LocalSpeechEngine` with 1, 2, and 4 threads; two independent `LocalSpeechEngine` instances with 1 and 2
threads each, each fed serially. For SenseVoice only, two multi-stream batch configurations use `OfflineRecognizer.decode(OfflineStream[])`
directly (the engine exposes no batch API) with a batch size of 4 and a 20 ms fill window. With two engines, each utterance goes
to the engine with the least queued plus in-flight work, and equal loads rotate so neither engine is systematically preferred.

**Timing.** The bench owns the queue in front of each engine and feeds it serially. This is deliberate: `LocalSpeechEngine` keeps
a single-slot queue and drops submissions when it is busy, so submitting from ten threads directly would measure dropping instead
of decoding. Queue wait is submit → dequeue, decode time is dequeue → result, and end-to-end is submit → result. An utterance
misses the deadline when its end-to-end time exceeds 8 s. Language is auto-detected for every configuration (the mod's default
speech-language setting), because a batch shares one recogniser configuration and per-utterance hints are impossible there.
Percentiles are nearest-rank. RSS is the process working set sampled every 500 ms; total CPU is process CPU time over the
measurement window, so 100% is one saturated core and values above 100% span several cores. A decode that throws, or an engine
that leaves the available state, aborts the run instead of being counted as fast successful throughput.

**Reproduce.** `tools/voice-bench/run_concurrency_bench.ps1 -DataDirectory <dir with manifest.tsv>` runs all three models and
writes one TSV per model plus a log. Each TSV row is a scenario or a configuration aggregate.

## Results

The `Utterances/s` column of the per-configuration tables is bounded above by the offered load (171 utterances over roughly
175 s of speech timeline, about 1.0/s), so it mostly shows that the configuration kept up. The saturated-backlog tables are the
ones that show capacity.

### SenseVoice Small

| Configuration | Utterances/s | Queue wait p50 / p95 / p99 (s) | Decode p50 / p95 / p99 (s) | End-to-end p50 / p95 / p99 (s) | 8 s misses | Peak RSS (MiB) | Total CPU |
|---|---:|---|---|---|---:|---:|---:|
| 1 engine, 1 thread | 0.971 | 0.000 / 0.669 / 1.253 | 0.283 / 0.480 / 0.585 | 0.360 / 1.024 / 1.818 | 0.0% | 588 | 25% |
| 1 engine, 2 threads | 0.977 | 0.000 / 0.340 / 0.591 | 0.172 / 0.307 / 0.344 | 0.212 / 0.640 / 0.898 | 0.0% | 624 | 56% |
| 1 engine, 4 threads | 0.981 | 0.000 / 0.169 / 0.346 | 0.127 / 0.226 / 0.246 | 0.156 / 0.330 / 0.535 | 0.0% | 699 | 122% |
| 2 engines, 1 thread each | 0.975 | 0.000 / 0.160 / 0.384 | 0.264 / 0.533 / 0.578 | 0.288 / 0.642 / 0.912 | 0.0% | 1001 | 27% |
| 2 engines, 2 threads each | 0.981 | 0.000 / 0.097 / 0.205 | 0.199 / 0.335 / 0.482 | 0.205 / 0.372 / 0.487 | 0.0% | 1044 | 71% |
| 1 engine, 2 threads, batch 4 | 0.977 | 0.021 / 0.188 / 0.570 | 0.226 / 0.754 / 0.931 | 0.240 / 0.816 / 1.415 | 0.0% | 871 | 55% |
| 1 engine, 4 threads, batch 4 | 0.979 | 0.021 / 0.128 / 0.312 | 0.167 / 0.326 / 0.557 | 0.183 / 0.381 / 0.705 | 0.0% | 871 | 123% |

| Configuration | Backlog utterances/s | Queue wait p50 / p95 / p99 (s) | End-to-end p50 / p95 / p99 (s) | 8 s misses | Total CPU |
|---|---:|---|---|---:|---:|
| 1 engine, 1 thread | 2.566 | 5.471 / 10.875 / 11.267 | 5.858 / 11.267 / 11.685 | 36.7% | 96% |
| 1 engine, 2 threads | 4.185 | 3.246 / 6.684 / 6.905 | 3.558 / 6.905 / 7.166 | 0.0% | 196% |
| 1 engine, 4 threads | 5.453 | 2.516 / 5.114 / 5.284 | 2.718 / 5.284 / 5.493 | 0.0% | 386% |
| 2 engines, 1 thread each | 4.929 | 2.691 / 5.328 / 5.687 | 3.106 / 5.765 / 6.072 | 0.0% | 193% |
| 2 engines, 2 threads each | 6.764 | 2.014 / 3.945 / 4.139 | 2.289 / 4.189 / 4.414 | 0.0% | 380% |
| 1 engine, 2 threads, batch 4 | 3.831 | 3.228 / 7.351 / 7.351 | 4.258 / 7.826 / 7.826 | 0.0% | 192% |
| 1 engine, 4 threads, batch 4 | 5.113 | 2.031 / 5.479 / 5.479 | 2.907 / 5.858 / 5.858 | 0.0% | 383% |

| Configuration | 1 speaker | 3 speakers | 5 speakers | 10 speakers |
|---|---|---|---|---|
| 1 engine, 1 thread | 0% / 0.5 s | 0% / 0.5 s | 0% / 0.7 s | 0% / 1.8 s |
| 1 engine, 2 threads | 0% / 0.4 s | 0% / 0.3 s | 0% / 0.5 s | 0% / 0.9 s |
| 1 engine, 4 threads | 0% / 0.2 s | 0% / 0.3 s | 0% / 0.3 s | 0% / 0.5 s |
| 2 engines, 1 thread each | 0% / 0.6 s | 0% / 0.6 s | 0% / 0.6 s | 0% / 0.9 s |
| 2 engines, 2 threads each | 0% / 0.4 s | 0% / 0.7 s | 0% / 0.5 s | 0% / 0.4 s |
| 1 engine, 2 threads, batch 4 | 0% / 0.3 s | 0% / 0.4 s | 0% / 0.5 s | 0% / 1.4 s |
| 1 engine, 4 threads, batch 4 | 0% / 0.3 s | 0% / 0.4 s | 0% / 0.3 s | 0% / 0.7 s |

The last table is the 8 s miss rate and the worst end-to-end p95 across the three realistic patterns for that speaker count.

### Whisper Base

| Configuration | Utterances/s | Queue wait p50 / p95 / p99 (s) | Decode p50 / p95 / p99 (s) | End-to-end p50 / p95 / p99 (s) | 8 s misses | Peak RSS (MiB) | Total CPU |
|---|---:|---|---|---|---:|---:|---:|
| 1 engine, 1 thread | 0.845 | 0.844 / 9.767 / 12.733 | 0.652 / 1.176 / 1.416 | 1.539 / 10.655 / 13.883 | 9.4% | 708 | 55% |
| 1 engine, 2 threads | 0.920 | 0.434 / 4.829 / 6.474 | 0.492 / 0.841 / 0.954 | 0.939 / 5.555 / 7.185 | 0.0% | 730 | 140% |
| 1 engine, 4 threads | 0.928 | 0.416 / 3.749 / 5.116 | 0.455 / 0.828 / 0.923 | 0.845 / 4.363 / 5.806 | 0.0% | 802 | 312% |
| 2 engines, 1 thread each | 0.942 | 0.000 / 2.214 / 3.125 | 0.768 / 1.347 / 1.484 | 0.922 / 3.240 / 4.125 | 0.0% | 1208 | 68% |
| 2 engines, 2 threads each | 0.954 | 0.000 / 1.229 / 1.739 | 0.583 / 1.079 / 1.226 | 0.668 / 2.053 / 2.960 | 0.0% | 1247 | 173% |

| Configuration | Backlog utterances/s | Queue wait p50 / p95 / p99 (s) | End-to-end p50 / p95 / p99 (s) | 8 s misses | Total CPU |
|---|---:|---|---|---:|---:|
| 1 engine, 1 thread | 1.108 | 13.058 / 25.202 / 26.277 | 14.221 / 26.277 / 27.064 | 73.3% | 98% |
| 1 engine, 2 threads | 1.487 | 9.598 / 18.810 / 19.484 | 10.170 / 19.484 / 20.162 | 63.3% | 280% |
| 1 engine, 4 threads | 1.543 | 9.206 / 18.138 / 18.639 | 9.886 / 18.639 / 19.436 | 63.3% | 623% |
| 2 engines, 1 thread each | 1.908 | 7.344 / 14.659 / 14.698 | 8.115 / 15.719 / 15.721 | 53.3% | 194% |
| 2 engines, 2 threads each | 2.240 | 6.278 / 11.985 / 12.774 | 7.025 / 12.823 / 13.392 | 46.7% | 515% |

| Configuration | 1 speaker | 3 speakers | 5 speakers | 10 speakers |
|---|---|---|---|---|
| 1 engine, 1 thread | 0% / 1.2 s | 0% / 1.4 s | 0% / 2.4 s | 18% / 13.9 s |
| 1 engine, 2 threads | 0% / 0.8 s | 0% / 0.9 s | 0% / 1.5 s | 0% / 7.2 s |
| 1 engine, 4 threads | 0% / 0.9 s | 0% / 0.9 s | 0% / 1.5 s | 0% / 5.8 s |
| 2 engines, 1 thread each | 0% / 1.2 s | 0% / 1.4 s | 0% / 1.6 s | 0% / 4.1 s |
| 2 engines, 2 threads each | 0% / 0.9 s | 0% / 1.2 s | 0% / 1.1 s | 0% / 3.0 s |

### Whisper Small

| Configuration | Utterances/s | Queue wait p50 / p95 / p99 (s) | Decode p50 / p95 / p99 (s) | End-to-end p50 / p95 / p99 (s) | 8 s misses | Peak RSS (MiB) | Total CPU |
|---|---:|---|---|---|---:|---:|---:|
| 1 engine, 1 thread | 0.426 | 10.020 / 49.036 / 62.167 | 2.102 / 3.461 / 3.715 | 12.289 / 52.017 / 65.314 | 63.2% | 1210 | 84% |
| 1 engine, 2 threads | 0.524 | 6.946 / 36.612 / 46.865 | 1.667 / 2.776 / 3.060 | 8.636 / 38.689 / 49.456 | 52.0% | 1261 | 202% |
| 1 engine, 4 threads | 0.522 | 6.658 / 36.577 / 46.816 | 1.543 / 2.801 / 3.102 | 8.428 / 39.020 / 49.214 | 50.9% | 1322 | 425% |
| 2 engines, 1 thread each | 0.597 | 3.860 / 25.007 / 31.868 | 2.403 / 4.121 / 4.392 | 6.107 / 28.454 / 35.276 | 42.7% | 2235 | 136% |
| 2 engines, 2 threads each | 0.666 | 2.594 / 21.489 / 28.154 | 2.039 / 3.634 / 4.086 | 4.793 / 23.442 / 30.660 | 35.7% | 2271 | 314% |

| Configuration | Backlog utterances/s | Queue wait p50 / p95 / p99 (s) | End-to-end p50 / p95 / p99 (s) | 8 s misses | Total CPU |
|---|---:|---|---|---:|---:|
| 1 engine, 1 thread | 0.380 | 37.842 / 73.896 / 76.421 | 40.766 / 76.421 / 78.934 | 93.3% | 98% |
| 1 engine, 2 threads | 0.475 | 30.995 / 58.553 / 60.350 | 33.264 / 60.350 / 63.087 | 90.0% | 234% |
| 1 engine, 4 threads | 0.484 | 29.345 / 58.149 / 60.050 | 30.607 / 60.050 / 62.012 | 90.0% | 493% |
| 2 engines, 1 thread each | 0.604 | 21.371 / 43.681 / 46.935 | 25.175 / 46.935 / 49.698 | 86.7% | 185% |
| 2 engines, 2 threads each | 0.706 | 18.264 / 38.979 / 39.108 | 20.879 / 42.091 / 42.461 | 86.7% | 440% |

| Configuration | 1 speaker | 3 speakers | 5 speakers | 10 speakers |
|---|---|---|---|---|
| 1 engine, 1 thread | 0% / 3.6 s | 19% / 14.2 s | 60% / 27.1 s | 84% / 65.3 s |
| 1 engine, 2 threads | 0% / 2.8 s | 0% / 6.5 s | 42% / 19.4 s | 78% / 49.5 s |
| 1 engine, 4 threads | 0% / 2.8 s | 0% / 6.3 s | 38% / 18.0 s | 78% / 49.2 s |
| 2 engines, 1 thread each | 0% / 3.7 s | 0% / 5.9 s | 18% / 12.5 s | 72% / 35.3 s |
| 2 engines, 2 threads each | 0% / 2.7 s | 0% / 3.9 s | 7% / 9.8 s | 64% / 30.7 s |

## Findings

**Extra onnxruntime threads are a poor way to buy throughput.** On this CPU, going from one thread to four on a single engine
raises Whisper Base capacity from 1.108 to 1.543 utterances/s while total CPU rises from 98% to 623%: about six times the CPU for
1.4 times the work. Whisper Small is worse (0.380 to 0.484 utterances/s for 98% to 493% CPU). Per-utterance decode time does
improve (Whisper Small p50 2.102 s → 1.543 s), but nowhere near enough to offset the CPU cost, and on a machine that also runs
Minecraft that CPU is the scarce resource.

**A second engine scales better than more threads.** Two engines with one thread each reach 1.908 utterances/s on Whisper Base
at 194% CPU, beating one engine with four threads (1.543/s at 623% CPU) on both throughput and CPU, at the cost of about 407 MiB
of extra resident memory. For Whisper Small, two engines with two threads each reach 0.706/s against 0.484/s for one engine with
four threads. Independent recogniser instances parallelise; onnxruntime threads inside one instance largely do not.

**Whisper's fixed padding sets the floor.** Whisper pads each utterance to at least utterance length + 10 s and caps it at 30 s,
and decodes one stream at a time, so a 5 s utterance costs about 2 s of decode even on Whisper Small. That cost is per utterance
and cannot be removed by adding threads, which is why Whisper Small stays above 8 s for most ten-speaker traffic in every
configuration.

**SenseVoice has ample headroom.** Even one thread never misses the 8 s deadline under realistic traffic, and it keeps its
end-to-end p99 under 2 s at ten speakers. Its capacity is 2.566/s on one thread and 5.453/s on four.

**Multi-stream batching does not pay for SenseVoice.** Batching is worse than plain serial decode at the same thread count on
both capacity and latency: 3.831 against 4.185 utterances/s at two threads, and 5.113 against 5.453 at four, while the realistic
end-to-end p95 rises (0.640 s → 0.816 s at two threads) because every utterance waits up to the 20 ms fill window. Batching also
forces one recogniser configuration per batch, so per-utterance language hints are unavailable. There is no case for it here.

## Recommendation

**Adopted design: an elastic pool of independent engines.** The tables above say that capacity has to come from more
recognizer instances, not from more threads inside one, so the local provider now runs a pool of `LocalSpeechEngine`
slots. Each slot owns its recognizer and its thread, and the pool starts with one slot, loads another only when an
utterance is already waiting and every loaded slot is busy, and closes slots that stayed idle for 60 s while keeping at
least one. Loading happens in the background, so neither the game thread nor a decoding slot ever waits for a model.

**Why a pool rather than a fixed pair.** A fixed second engine would pay its memory on every server, including the
single-player case where one engine never misses a deadline. Growing on demand keeps the quiet case at one engine and
gives the busy case the second engine exactly when the queue proves it is needed. On Whisper Base the second engine is
the decisive step: ten speakers go from 7.2 s to 4.1 s end-to-end p95 with one thread per engine, and to 3.0 s with two,
while one engine with four threads only reaches 5.8 s at 312% CPU. Growth is triggered by waiting work, so the pool
converges on the number of engines the offered load actually needs.

**Auto size rule.** `voiceLocalMaxEngines` is `0` for auto, otherwise 1–4. Auto is
`clamp(availableProcessors / 3, 1, 4)`: one slot per three logical processors, which leaves the render thread, the
garbage collector, and the rest of the game the cores they need, and matches the measured cost of a two-thread slot
(Whisper Base at two threads already uses 140% CPU). Auto is capped at two for Whisper Small and Parakeet TDT 0.6B v3,
because those models need about 1.2 GiB resident per engine (Whisper Small: 1261 MiB for one engine at two threads, 2271 MiB for two),
so a larger pool would trade a machine's memory for a latency gain the model cannot deliver anyway: Whisper Small still
misses 64% of ten-speaker utterances with two engines at two threads each.

**Memory guard.** Before loading an extra slot the pool reads free physical memory and skips growth when it is below
twice the model's on-disk size plus 512 MiB, logging that decision once at info. A slot is a mapped copy of the model
plus decode workspace, so the guard keeps the machine from swapping on a server that already has a large world loaded;
the pool then simply stays at its current size and the 5 s staleness valve handles the overload.

**Threads per slot stay at two.** The default two threads is the measured sweet spot for one engine, and the ceiling of
four is unchanged. Raising it is the worst lever in the tables: Whisper Base goes from 1.108 to 1.543 utterances/s while
total CPU rises from 98% to 623%.

**Per model.** Whisper Base is the model the pool is designed for: it meets the deadline at every measured speaker count
with one engine and reaches 3.0 s at ten speakers with two. SenseVoice Small needs no second engine (one engine at two
threads already gives a 0.9 s end-to-end p99 at ten speakers), so Auto keeps it at one on small machines and growth only
happens if a real queue appears. Whisper Small remains unusable at ten speakers in every measured configuration; the
cap of two engines and the memory guard keep it from consuming the machine for a gain it cannot deliver.

## Caveats

- All numbers are without Minecraft running. The game's render thread and the JVM's garbage collector share these cores, so
  treat the 8 s miss rates as optimistic.
- The bench queues in front of each engine. `LocalSpeechEngine` itself keeps a one-slot queue and drops submissions when busy, so
  a production build that submits from many threads at once will drop utterances rather than queue them; the queue waits above are
  what a caller would see if nothing were dropped.
- Language is auto-detected in every configuration. A configured language hint would be somewhat cheaper for Whisper and changes
  SenseVoice's language handling, but the comparison between configurations is unaffected.
- Only three utterances per speaker are submitted, so the per-speaker-count tables have 9, 27, 45, and 90 samples per cell. The
  per-configuration tables aggregate 171 samples. p99 at one and three speakers is therefore close to the maximum observed.
- Omnilingual 300M was not measured; its CTC implementation disables batching and it has the least headroom of the four models in
  `docs/voice-bench-results.md`.
