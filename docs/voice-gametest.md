# Voice caption client game test

This client game test exercises caption lifecycle and UI in a real Minecraft 26.4 Fabric client and a singleplayer world. With SVC enabled, it streams a generated speech clip through a real SVC entity audio channel and Opus encoder, waits for the complete 20 ms frame stream, verifies Chatglot's per-frame gates, recognizes the utterance with local `whisper-base`, and asserts the transcript appears under the speaking entity's UUID. It then mutes that entity through SVC's client volume config and proves the received frames are rejected as muted without creating another caption. The SVC run captures the recognized caption in the HUD (the streamed source is a pig entity), rendering screenshots, and voice-settings screenshots. The no-SVC run asserts that the voice settings category is absent and takes no voice-settings screenshots.

## Requirements

- Java 25 and the repository's normal Gradle prerequisites.
- Windows with an installed SAPI voice for the generated speech fixture.
- For the SVC end-to-end run: the complete `whisper-base` model directory, installed outside the repository before launch. The test fails if SVC is loaded but the model or generated WAV is missing.
- Simple Voice Chat Fabric `2.6.27+26.4`, pinned by Modrinth version ID `w85ffdYQ` and SHA-512 `941148742d9689781725619297e8c98d1175f574644b87f2b7eebb02c67fab9d159b3eac492aa036ddb01bbc137a68c177693dc9b63b136357bb87649b7f5191`. Gradle downloads and verifies the jar under `fabric/build/voice-gametest-deps/`; it is used only by the gametest development launch.

If `%TEMP%\chatglot-whisper\whisper-base` does not exist, fetch the catalog models outside the repository with the existing tooling (the script downloads each catalog model into its own subdirectory):

```powershell
python tools/voice-bench/fetch_models.py "$env:TEMP\chatglot-whisper"
```

The `whisper-base` folder contains `base-encoder.int8.onnx`, `base-decoder.int8.onnx`, and `base-tokens.txt`. Pass that folder with `-Pvoice_gametest_model_dir=...`:

```powershell
./gradlew.bat runClientGameTest --no-daemon `
  -Pvoice_gametest_svc_enabled=true `
  -Pvoice_gametest_model_dir="$env:TEMP/chatglot-whisper/whisper-base"
```

The test stages the files into the run's game directory. It does not download the model itself.

## Runs

Minecraft 26.4 renders with Vulkan by default. On an NVIDIA RTX 3060 (driver 610.88), the test's in-world window resize lost the Vulkan device (`VK_ERROR_DEVICE_LOST`) before any Chatglot assertion ran. Add `-Pgametest_graphics_backend=opengl` to any run below to launch with `--graphicsBackend opengl`; the run directory is recreated for every launch, so `options.txt` cannot carry this setting.

Run the no-SVC case:

```powershell
./gradlew.bat runClientGameTest --no-daemon -Pvoice_gametest_svc_enabled=false
```

This launch omits the voicechat jar from its runtime classpath, asserts that the Chatglot config screen has no voice category tab, and takes no voice-settings screenshots. It still captures the non-voice rendering screenshots. JVM class-load records are written to `fabric/build/run/clientGameTest/voice-gametest-classload.log`; the log can be checked for `de.maxhenkel.voicechat` to confirm no SVC classes were loaded. Minecraft's `latest.log` is at `fabric/build/run/clientGameTest/logs/latest.log`.

Run the required end-to-end case with the pinned client/server mod, generated SAPI WAV, and external model. The voice-settings screenshots cover 1920x1080 at GUI scales 2 and 3, plus 1280x720 at GUI scale 2 and Auto (which resolves to 3). The 1920x1080 Auto case resolves to GUI scale 4 and has the same effective ModDeck layout as explicit GUI scale 2, so it is omitted as a duplicate. ModDeck's top-right “Auto” selector changes the theme; its UI automatically uses a 0.5 internal scale below 760 Minecraft logical pixels. The screenshot cases therefore include both full-size and compact layouts. Each settings state is scrolled and captured in as many pages as needed to show every displayed row fully at least once. Screenshot names include the window size, GUI scale (including Auto's resolved scale), state, and page. The five states are local recognition with the model installed, local recognition without the model, OpenAI-compatible recognition, Gemini recognition, and captions disabled. The model-control assertion checks both model states; Delete is visible only when the selected model is installed. The provider-specific screenshots show only their applicable settings; the disabled case shows the options below the toggle disabled.

```powershell
./gradlew.bat runClientGameTest --no-daemon `
  -Pvoice_gametest_svc_enabled=true `
  -Pvoice_gametest_model_dir="$env:TEMP/chatglot-whisper/whisper-base"
```

The test-only SVC plugin completes SVC's first-run onboarding, waits until the server-created entity is present in the client world, and only then starts the entity audio player. It waits for playback completion rather than stopping at the first received frame. The log records actual encoded frames sent and decoded `ClientReceiveSoundEvent.EntitySound` frames received; up to 5% loss (minimum three frames) and the single end-of-stream flush event are allowed. The fixture audits each received frame against Chatglot's current mute, range, and audio gate predicates, reporting accepted, muted, out-of-range, unavailable-entity, and other gate-rejected counts. The transcript assertion confirms the production plugin submitted and segmented the audio before local recognition. The transcript is compared case- and punctuation-insensitively against “Hello, this is a voice caption test.” The second stream sets the entity's SVC volume to zero, requires the incoming frames to be classified as muted, and asserts the caption count is unchanged; the original volume is restored afterward. There is no direct-PCM fallback.

Screenshots are written to `fabric/build/run/clientGameTest/screenshots/`, including `voice-e2e-caption-hud.png` with the recognized SVC caption visible and the voice-settings captures described above. Copy the screenshots and run log to the persistent artifact folder with:

```powershell
$screenshotDir = 'fabric/build/run/clientGameTest/screenshots'
$artifactDir = 'C:/lw/_artifacts/chatglot-voice/e2e2'
New-Item -ItemType Directory -Path $artifactDir -Force | Out-Null
Get-ChildItem -Path (Join-Path $screenshotDir '*voice-*.png') | Copy-Item -Destination $artifactDir -Force
Copy-Item -LiteralPath 'fabric/build/run/clientGameTest/logs/latest.log' -Destination $artifactDir -Force
```

The no-SVC run also produces `voice-gametest-classload.log` beside `screenshots/`; preserve it and `logs/latest.log` outside `fabric/build/run/clientGameTest/` before the next run, which clears that directory. The gametest source set and pinned SVC jar are development-only and excluded from the release mod jar.
