# Voice caption client game test

This client game test exercises caption lifecycle and UI in a real Minecraft 26.3 Fabric client and a singleplayer world. With SVC enabled, it streams a generated speech clip through a real SVC entity audio channel and Opus encoder, waits for the complete 20 ms frame stream, verifies Chatglot's per-frame gates, recognizes the utterance with local `whisper-base`, and asserts the transcript appears under the speaking entity's UUID. It then mutes that entity through SVC's client volume config and proves the received frames are rejected as muted without creating another caption. The test captures the recognized caption in the HUD (the streamed source is a pig entity) plus the existing rendering and settings screenshots.

## Requirements

- Java 25 and the repository's normal Gradle prerequisites.
- Windows with an installed SAPI voice for the generated speech fixture.
- For the SVC end-to-end run: the complete `whisper-base` model directory, installed outside the repository before launch. The test fails if SVC is loaded but the model or generated WAV is missing.
- Simple Voice Chat Fabric `2.6.27+26.3`, pinned by Modrinth version ID `x9jLR94Q` and SHA-512 `f2de66761c0f249bb0f9a4b348f98b97ab4e89d3ed3fd37638420364b7431b757933aa08c0cc3e7ba3dd85a602d6c2de313c2309fc587e93cabf31fc5f6df27e`. Gradle downloads and verifies the jar under `fabric/build/voice-gametest-deps/`; it is used only by the gametest development launch.

Fetch the catalog models outside the repository with the existing tooling (the script downloads each catalog model into its own subdirectory):

```powershell
python tools/voice-bench/fetch_models.py "$env:TEMP\chatglot-voice-models"
```

The `whisper-base` folder contains `base-encoder.int8.onnx`, `base-decoder.int8.onnx`, and `base-tokens.txt`. Pass that folder as a Gradle JVM property (or use `-Pvoice_gametest_model_dir=...`):

```powershell
./gradlew.bat '-Dchatglot.voice.gametest.model-dir=C:\path\to\chatglot-voice-models\whisper-base' `
  runClientGameTest --no-daemon -Pvoice_gametest_svc_enabled=true
```

The test stages the files into the run's game directory. It does not download the model itself.

## Runs

Run the optional no-SVC case with the property default (or explicitly):

```powershell
./gradlew.bat runClientGameTest --no-daemon -Pvoice_gametest_svc_enabled=false
```

This optional launch omits the voicechat jar from its runtime classpath and writes JVM class-load records to `fabric/build/run/clientGameTest/voice-gametest-classload.log`. The log can be checked for `de.maxhenkel.voicechat` to confirm no SVC classes were loaded. Minecraft's `latest.log` is at `fabric/build/run/clientGameTest/logs/latest.log`.

Run the required end-to-end case with the pinned client/server mod, generated SAPI WAV, and external model:

```powershell
./gradlew.bat '-Dchatglot.voice.gametest.model-dir=C:\path\to\chatglot-voice-models\whisper-base' `
  runClientGameTest --no-daemon -Pvoice_gametest_svc_enabled=true
```

The test-only SVC plugin completes SVC's first-run onboarding, waits until the server-created entity is present in the client world, and only then starts the entity audio player. It waits for playback completion rather than stopping at the first received frame. The log records actual encoded frames sent and decoded `ClientReceiveSoundEvent.EntitySound` frames received; up to 5% loss (minimum three frames) and the single end-of-stream flush event are allowed. The fixture audits each received frame against Chatglot's current mute, range, and audio gate predicates, reporting accepted, muted, out-of-range, unavailable-entity, and other gate-rejected counts. The transcript assertion confirms the production plugin submitted and segmented the audio before local recognition. The transcript is compared case- and punctuation-insensitively against “Hello, this is a voice caption test.” The second stream sets the entity's SVC volume to zero, requires the incoming frames to be classified as muted, and asserts the caption count is unchanged; the original volume is restored afterward. There is no direct-PCM fallback.

Screenshots are written to `fabric/build/run/clientGameTest/screenshots/`, including `voice-e2e-caption-hud.png` with the recognized SVC caption visible. Copy the screenshots and run log to the persistent artifact folder with:

```powershell
$screenshotDir = 'fabric/build/run/clientGameTest/screenshots'
$artifactDir = 'C:/lw/_artifacts/chatglot-voice/e2e2'
New-Item -ItemType Directory -Path $artifactDir -Force | Out-Null
Get-ChildItem -Path (Join-Path $screenshotDir '*voice-*.png') | Copy-Item -Destination $artifactDir -Force
Copy-Item -LiteralPath 'fabric/build/run/clientGameTest/logs/latest.log' -Destination $artifactDir -Force
```

The no-SVC run also produces `voice-gametest-classload.log` beside `screenshots/`; preserve it and `logs/latest.log` outside `fabric/build/run/clientGameTest/` before the next run, which clears that directory. The gametest source set and pinned SVC jar are development-only and excluded from the release mod jar.
