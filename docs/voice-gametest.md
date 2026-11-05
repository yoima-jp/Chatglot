# Voice caption client game test

This client game test exercises caption lifecycle and UI in a real Minecraft 26.3 Fabric client and a singleplayer world. It captures screenshots for above-head captions, HUD-only captions, long Japanese wrapping, out-of-view HUD fallback, and the Voice Captions settings category. When an external `whisper-base` model directory is supplied, it also recognizes generated speech and asserts a plausible transcript.

## Requirements

- Java 25 and the repository's normal Gradle prerequisites.
- Windows with an installed SAPI voice for the generated speech fixture.
- Optional for speech recognition: the complete `whisper-base` model directory from the existing installer or voice-bench tooling. No model is downloaded by the game test.
- Optional for network verification: Simple Voice Chat Fabric `2.6.27+26.3`, pinned by Modrinth version ID `x9jLR94Q` and SHA-512 `f2de66761c0f249bb0f9a4b348f98b97ab4e89d3ed3fd37638420364b7431b757933aa08c0cc3e7ba3dd85a602d6c2de313c2309fc587e93cabf31fc5f6df27e`. Gradle downloads and verifies the jar under `fabric/build/voice-gametest-deps/`; it is used only by the gametest development launch.

Set the optional model directory with a Gradle JVM system property. It must contain the model's catalog files, such as `base-encoder.onnx`, `base-decoder.onnx`, and `tokens.txt`:

```powershell
./gradlew.bat runClientGameTest --no-daemon -Dchatglot.voice.gametest.model-dir="C:\path\to\whisper-base"
```

The same property may be provided as `-Pvoice_gametest_model_dir=...`. If no complete model is available, the game test logs `VOICE_E2E_MODEL_SKIP` and still runs the rendering, settings, and optional SVC transport checks.

## Runs

Run the required no-SVC case with the property default (or explicitly):

```powershell
./gradlew.bat runClientGameTest --no-daemon -Pvoice_gametest_svc_enabled=false
```

This launch omits the voicechat jar from its runtime classpath and writes JVM class-load records to `fabric/build/run/clientGameTest/voice-gametest-classload.log`. The log can be checked for `de.maxhenkel.voicechat` to confirm no SVC classes were loaded. Minecraft's `latest.log` is at `fabric/build/run/clientGameTest/logs/latest.log`.

Run the SVC case with the pinned client/server mod and test-only server plugin:

```powershell
./gradlew.bat runClientGameTest --no-daemon -Pvoice_gametest_svc_enabled=true -Dchatglot.voice.gametest.model-dir="C:\path\to\whisper-base"
```

The test-only SVC plugin completes SVC's first-run onboarding and synchronizes the client state to `disabled=false` before playback, so incoming sound packets reach the receive pipeline. It asks the integrated server to play the SAPI-generated WAV through an entity channel and the public Opus encoder/player API. When the client receives decoded `ClientReceiveSoundEvent.EntitySound` frames, the test asserts a plausible transcript if a model is installed. If SVC playback starts but no decoded frames arrive, it logs the connection and playback state and submits the same 48 kHz PCM directly to `VoiceCaptionService`; transcript assertions require an installed model. After a real SVC transcript, the fixture sets that entity's SVC volume to zero through the test profile's volume config and verifies no additional caption is stored.

Screenshots are written to `fabric/build/run/clientGameTest/screenshots/`. Copy the six voice-caption screenshots to the persistent artifact folder with:

```powershell
$screenshotDir = 'fabric/build/run/clientGameTest/screenshots'
$artifactDir = 'C:/lw/_artifacts/chatglot-voice'
New-Item -ItemType Directory -Path $artifactDir -Force | Out-Null
Get-ChildItem -Path (Join-Path $screenshotDir '*voice-*.png') | Copy-Item -Destination $artifactDir -Force
```

The no-SVC run also produces `voice-gametest-classload.log` beside `screenshots/`; preserve it and `logs/latest.log` outside `fabric/build/run/clientGameTest/` before the next run, which clears that directory. The gametest source set and pinned SVC jar are development-only and excluded from the release mod jar.
