# Chatglot

[![Modrinth Downloads](https://img.shields.io/modrinth/dt/chatglot?logo=modrinth&label=Modrinth%20downloads)](https://modrinth.com/mod/chatglot)
[![Modrinth Version](https://img.shields.io/modrinth/v/chatglot?logo=modrinth&label=Latest%20Modrinth%20release)](https://modrinth.com/mod/chatglot/versions)
[![License: MIT](https://img.shields.io/github/license/yoima-jp/Chatglot)](LICENSE)
[![Minecraft](https://img.shields.io/badge/Minecraft-26.4.x-2ea043)](https://modrinth.com/mod/chatglot/versions)

![Chat translation examples](https://cdn.modrinth.com/data/cached_images/7225369d145f4b9bd970aa38485f37cbfe4782c3.png)
**Chatglot** is a Fabric client-side mod that translates Minecraft chat messages on the fly.  
A translate button (`✍` by default) is added to each chat message. Click it, or let auto-translate handle it, and the translated result is shown in chat either as a new line or by replacing the original message.

Client-side only. No server installation is required.

## Distribution

- [Download on Modrinth](https://modrinth.com/mod/chatglot)
- [Report issues on GitHub](https://github.com/yoima-jp/Chatglot/issues/new/choose)
- [View source on GitHub](https://github.com/yoima-jp/Chatglot)
- [Project roadmap](ROADMAP.md)

---

## Why Chatglot Matters

Minecraft servers often bring together players who do not share a common language. Chatglot helps those communities communicate by making chat translation available as a client-side Fabric mod, so servers do not need to install or trust a server-side plugin.

The project focuses on practical choice and transparency:

- Multiple translation providers so users can choose by cost, privacy, quality, and availability
- A local TranslateGemma backend option for users who prefer local inference
- Clear privacy notes for every provider that can receive chat text
- Compatibility maintenance for current Minecraft and Fabric versions
- Public distribution through Modrinth with source, issue reporting, and MIT licensing

## Features

- Translate button appended to every chat message (configurable label)
- Click-to-translate or automatic translation
- Free Google Translate web translation by default, with no key or setup required
- Persistent local translation cache to avoid repeating the same provider request
- Result shown as a new line **or** replaces the original chat message
- Open the settings screen with `F8` or `/chatglot config`
- Translate a specific message with `/chatglot translate <id>`
- Run `/chatglot diagnose` to send the test text `Hello` to the selected provider and show the translation time and result. For TranslateGemma, the command also reports the local backend status first.
- Translation errors show a short reason; hover for provider and diagnostic details, or open settings from supported errors. Repeated automatic failures are limited to one chat notice per provider and error kind every 30 seconds, and circuit-breaker pauses are reported.
- Aim at a sign or hanging sign and press `G` to translate the face you are looking at. Rebind it in Minecraft's Controls settings.
- Sign translations appear in a lower-screen panel and disappear 0.8 seconds after looking away. All four lines are translated together; the sign itself is never changed.
- Sign translation is manual only. Matching text, target language, and provider reuse an in-memory cache until you leave the world.
- In a written book or lectern, press `G` or `Translate` to translate the current page only. The button sits below the vanilla menu row; page changes never start a request on their own. The button can be hidden in settings while `G` remains available.
- In a writable book, use `Translate` to translate the current page. `G` remains available for typing, and the editor is disabled while translated text is shown. Translation never changes the book's page contents; hiding the shared button option disables translation for writable books.
- In the chat input, choose an outgoing language and translate your draft to preview it. Apply the preview with `Tab` or a click; the incoming-chat target language remains separate.
- Optional voice captions transcribe and translate other players' Simple Voice Chat speech, above the speaker or in a HUD feed.
- Voice captions run on your client; the server does not need Chatglot.
![Config GUI](https://cdn.modrinth.com/data/cached_images/166cb33a9ad36001e34402412d0574044f5cdefd.jpeg)
---

## Voice captions (Simple Voice Chat)

Voice captions are **off by default**. When enabled, Chatglot transcribes speech from other players over Simple Voice Chat and translates it with your selected translation provider. Captions appear above a visible speaker; group or non-positional audio and speakers outside your view use the HUD feed.

### Requirements

- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) on your client and a Simple Voice Chat server, as required by the voice chat mod. Chatglot requires Simple Voice Chat `2.6.19` or later. The **Voice captions** settings tab appears only while Simple Voice Chat is installed on your client.
- Chatglot is client-side; other players and the server do not need Chatglot.
- Local recognition's bundled native runtime supports Windows x64, macOS x64/arm64, and Linux x64/arm64.

### Speech recognition

Choose a recognition provider in the **Voice captions** settings category. **Local engine** is the default provider and runs on your PC using the bundled sherpa-onnx runtime. Model files are not bundled or fetched automatically: select a model and click **Download** (or explicitly install it with the command below). Whisper Base is selected by default as the recommended model; it is still downloaded only after you click **Download**.

The table uses each model's automatic-language mode where available. Download sizes are approximate; speed is the median decode time for a six-second clip, and RSS is process memory after the benchmark run.

| Model | Download | Languages | Six-second decode / RTF; RSS after run | Guidance |
|---|---:|---|---|---|
| Whisper Tiny | ~104 MB | Multilingual; nine benchmark languages | 0.82 s / 0.105; 557 MiB | Fast and light, with lower transcription accuracy. |
| Whisper Base (**recommended default choice**) | ~161 MB | Multilingual; nine benchmark languages | 0.67 s / 0.138; 682 MiB | Best balance; automatic language ID was German and Portuguese 7/8, and 8/8 for the other seven tested languages. |
| Whisper Small | ~375 MB | Multilingual; nine benchmark languages | 2.09 s / 0.390; 1,171 MiB | Best tested Whisper accuracy, with higher memory use and latency. |
| SenseVoice Small | ~240 MB | Chinese, English, Japanese, Korean, Cantonese | 0.28 s / 0.048; 578 MiB | Very fast for supported languages; its results on the other tested languages were poor. |
| Omnilingual 300M | ~328 MB | 1,600+ languages | 2.56 s / 0.424; 844 MiB | Broad coverage, but slower and without language IDs or punctuation. |
| Parakeet TDT 0.6B v3 | ~671 MB | 25 European languages | 0.41 s / 0.073; 1,233 MiB | Most accurate on the six tested European languages; no language ID and no Japanese, Chinese, or Korean. |

These are FLEURS results using eight clips per language after a simulated Simple Voice Chat Opus encode/decode, measured on a desktop CPU. They were not measured under Minecraft load; see the [full benchmark results](docs/voice-bench-results.md).

Parakeet TDT 0.6B v3 is NVIDIA's [parakeet-tdt-0.6b-v3](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) in the sherpa-onnx ONNX export, licensed under [CC-BY-4.0](https://creativecommons.org/licenses/by/4.0/). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

- **OpenAI-compatible API** sends audio to an OpenAI-compatible transcription endpoint such as OpenAI, Groq, or a self-hosted service. Configure the base URL, model, and speech API key. If the speech key is blank and the base URL is OpenAI's default, Chatglot uses your existing OpenAI API key.
- **Gemini API** uses your configured Gemini API key and speech model.
- **Speech language** is a dropdown with **Auto** and every language the bundled Whisper models accept as a hint. A selected language is stored as a language code and used as a recognition hint; choose **Auto** to let supported models detect it. SenseVoice offers its own five languages plus Auto, and models that take no hint (Omnilingual, Parakeet) hide the row.

The **Caption display** setting chooses one of four modes:

- **Above player (HUD if not visible)** (default): the caption is drawn above the speaker's head; speakers that are not rendered (off screen, too far away, or hidden behind a wall where the name tag is not drawn) fall back to the HUD.
- **Above player only**: the caption is drawn above the speaker's head only and never appears on the HUD, so an unrendered speaker's caption is not shown at all.
- **Above player and HUD**: every caption is drawn above its speaker's head and listed on the HUD at the same time.
- **HUD only**: every caption is listed on the HUD and nothing is drawn in the world.

Caption duration is 2–20 seconds (6 by default); **Show original transcript** and **Translate captions** are enabled by default.

Above-player captions prioritize the newest utterance and its translation; the original transcript uses any remaining rows. Long text is shortened with an ellipsis when it exceeds the display limit.

Several nearby players can speak at once. Recognition is queued per speaker and served in turn, so one talkative player cannot delay everyone else, and each speaker's captions stay in the order they were spoken. The local engine runs an elastic pool of recognizer slots: it starts with one, loads another when an utterance is already waiting and every loaded slot is busy, and closes slots that stayed idle for a minute. **Parallel recognition** chooses the maximum (Auto by default, or 1–4); Auto is one slot per three logical processors, at most two for Whisper Small and Parakeet TDT 0.6B v3 because each of their engines needs about 1.2 GiB. An extra slot is skipped while free memory is below twice the model size plus 512 MiB. OpenAI-compatible and Gemini recognition transcribe one request per speaker, up to 16 at once, and honour a provider's `Retry-After` after HTTP 429 or 503 instead of retrying immediately. Speech that has already waited more than five seconds is dropped as an overload safety valve instead of appearing long after it was said, and a translation that would arrive after its caption expired is skipped, leaving the original transcript visible. Translations wait in a queue instead of failing when the limit is reached, and voice translations use their own lane so they are not serialised behind chat translations.

Captions are produced after a speaker pauses, not word by word. Someone who keeps talking is split at the first short breath after five seconds, and at the latest after ten seconds, so their captions appear while they continue. Accuracy varies with microphone quality, slang, and names. Local models use CPU and RAM while processing; a rare native speech-engine crash could close Minecraft.

### Commands and recordings

- `/chatglot voice model list`
- `/chatglot voice model install <id>`
- `/chatglot voice model delete <id>`
- `/chatglot voice record on|off`
- `/chatglot voice status` shows whether voice captions are on, Simple Voice Chat detection and API compatibility, the recognition provider, local model and engine state, how many local engines are loaded out of the maximum, and per-session counters (accepted, rejected, muted, out of range, recognized, translated, dropped frames, total dropped utterances with the per-stage breakdown: recognition queue full, stale before recognition, stale before translation, translation queue full, engine rejections, and captions superseded by a newer utterance, plus rate-limited retries). API keys are never printed.

`/chatglot voice record on` saves each incoming utterance as a WAV file in `<Minecraft game directory>/chatglot/voice-recordings/`; `off` stops recording. Recording stops after 250 WAV files or 256 MiB total. These saved files stay on your PC and are never uploaded by the recording feature; a selected API recognition provider may separately receive audio for transcription.

The bundled sherpa-onnx runtime and model attributions are listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

---

## Translation Providers

Chatglot supports multiple translation backends. Switch between them in the settings screen.

| Provider | Requires |
|---|---|
| `default` | Nothing. Uses Google's unofficial free web API, not the paid Cloud Translation API; no key, setup, or user server is required. Google may limit or change it without notice. |
| `gas` | Your own Google Apps Script web app URL |
| `deepl` | DeepL API key |
| `google` | Google Cloud Translation API key |
| `openai` | OpenAI API key |
| `custom_llm` | Custom OpenResponses or Chat Completions API |
| `gemini` | Gemini API key |
| `anthropic` | Anthropic API key |
| `azure` | Azure Translator API key + region |
| `codex` | Browser OAuth (one-time, token stored locally) |
| `translategemma_local` | Windows only. Downloads `llama.cpp` + a TranslateGemma GGUF model, then runs a local backend over `localhost` |

---

## Recommended Providers

- **`default`**: Free and ready to use without setup. This unofficial web API can be limited or stopped without notice; switch to another provider if that happens.
- **`GAS`**: Good if you want a free setup with your own Google account. Google Apps Script documents up to `5,000` Translate calls per day for consumer accounts, though quotas can change. See [Apps Script quotas](https://developers.google.com/apps-script/guides/services/quotas).
- **`TranslateGemma`**: A strong option if your PC has enough headroom for local inference. After setup, it runs locally over `localhost`, can be fast, and does not require a paid API for each request. It does require downloading the `llama.cpp` runtime and a TranslateGemma GGUF model.
- **`Codex`**: Recommended if you already subscribe to ChatGPT. OpenAI states that Codex is included with ChatGPT Plus, Pro, Business, Edu, and Enterprise plans, with plan-based limits. See [Using Codex with your ChatGPT plan](https://help.openai.com/en/articles/11369540-using-codex-with-your-chatgpt-plan).
- **`Azure`**: A good option if you want an official API with a free tier. Azure Translator `F0` includes `2 million` characters free per month according to Microsoft's pricing page. See [Azure Translator pricing](https://azure.microsoft.com/pricing/details/cognitive-services/translator/).

---

## Requirements

- Minecraft `26.4` (`26.4.x` compatible)
- [Fabric Loader](https://fabricmc.net/)
- [Fabric API](https://modrinth.com/mod/fabric-api)
- [ModDeck](https://modrinth.com/mod/mod-deck) `0.2.0` or newer *(required for in-game settings)*
- [ModMenu](https://modrinth.com/mod/modmenu) *(optional, recommended)*

---

## Configuration

The config file is located at `config/chatglot/chatglot.json`.

Key settings:

- `enabled` — Enable or disable the mod entirely
- `autoTranslateEnabled` — Toggle automatic translation
- `targetLanguage` — e.g. `JA`, `EN`, `EN-US`, `ZH-HANS` (defaults to your Minecraft language)
- `outgoingTargetLanguage` — default language for translating your own chat draft (defaults to English)
- `provider` — Choose your translation backend
- `overwriteOriginalWithTranslation` — Replace original message instead of adding a new line
- `appendTranslateButton` — Show or hide the `✍` button
- `translateButtonLabel` — Customize the button label
- `showTranslationPrefix` — Show or hide the translated-message prefix
- `preserveTextStyles` — Keep chat colors, formatting, and clickable links in translations (default: `true`). Turn it off on servers with rank tags or per-letter colors: the message is then translated as one plain sentence, which reads more naturally but drops the styling.
- `requestTimeoutSeconds` — Network timeout (`5`-`240` seconds)
- `maxConcurrentTranslations` — Max parallel translation requests (`1`-`16`)
  For `translategemma_local`, this also sets the managed `llama-server` `--parallel` value.
  Voice caption translations use their own lane of up to 8 requests and are not limited by this value.
- `voiceLocalMaxEngines` — Local recognizer slots to run at once (`0` = auto, otherwise `1`-`4`)
- `translationCacheEnabled` — Enable the local persistent translation cache (default: `true`)
- `translationCacheMaxEntries` — Maximum cache size, using least-recently-used eviction (default: `5000`)
- `useSharedAppDataSettings` — Share API keys, model settings, and local backend settings through `%LOCALAPPDATA%`

Successful translations are cached indefinitely until evicted by the LRU limit or cleared. Cache keys include the provider, languages, original text, and output-affecting provider settings; credentials and display settings are excluded. The file is `config/chatglot/translation-cache.json`. Clear it with `/chatglot cache clear` or the **Clear translation cache** button in settings. The file contains original text, including chat messages, in plain text.

---

## TranslateGemma Local Backend

`translategemma_local` is a Windows-only local translation option. It does not run inference inside the Minecraft JVM. Instead, it uses a separate local backend process over `127.0.0.1` / `localhost`.

When you use the TranslateGemma setup buttons in the config screen, Chatglot:

- Downloads a prebuilt `llama.cpp` Windows runtime
- Downloads a TranslateGemma GGUF model file
- Starts `llama-server.exe` locally and sends translation requests to that local server

The default model is `mradermacher/translategemma-4b-it-GGUF` using `translategemma-4b-it.Q4_K_M.gguf`.

By default, Chatglot stores the local backend runtime, model, logs, and state inside:

- `config/chatglot/local-backend/` when shared AppData settings are disabled
- `%LOCALAPPDATA%/ChatglotLocal/` when shared AppData settings are enabled

You can also override the runtime path, model path, download URL, or shared directory from the config screen.

---

## Shared Settings Storage

If `useSharedAppDataSettings` is enabled, Chatglot stores shared settings in `%LOCALAPPDATA%` so multiple launch profiles can reuse them.

This may include:

- API keys for supported translation providers
- Codex token file location and related model settings
- TranslateGemma local backend settings such as runtime path, model path, port, and shared directory

Shared settings are stored locally on your PC. They are not uploaded anywhere just because this option is enabled.

---

## Privacy Notice — External Data Transmission

Voice captions add a separate audio and transcript flow:

- **Local recognition** keeps other players' voice audio on this PC. Model files are fetched from Hugging Face only after you choose **Download** or run the explicit install command.
- **OpenAI-compatible and Gemini recognition** send other players' voice audio to the selected transcription service. Muted audio (volume 0) and audio outside Simple Voice Chat range are never processed.
- When **Translate captions** is enabled and translation is needed, the transcript goes to your selected translation provider. The default Google web translator is external, even with local recognition.
- When translation caching is enabled, caption transcripts and translations are stored in the existing local translation cache. Debug WAV recordings stay on your PC and are never uploaded by the recording feature; API recognition may separately send that audio for transcription.

**This mod sends chat text to external translation services.** The destination depends on the provider you select.

Running `/chatglot diagnose` sends the fixed test text `Hello` to the selected provider. Run it only if you are comfortable sending that test text to that provider.

Manually translating a sign also sends the text on its visible face to the selected provider under the same conditions below. Manually translating a page in a written, lectern, or writable book sends only that page's text to the selected provider. Translating a writable book never changes its page contents. Looking at a sign or opening a book alone does not send a request. The local TranslateGemma option keeps sign and book text local as well.

Translating a chat draft sends the text in the input field to the selected provider only when you press the translate button. Typing, opening the language picker, and previewing the field do not send the draft. The outgoing language setting is separate from the target used for incoming chat translation. With local TranslateGemma, the draft is sent only to the local backend.

- **`default` provider**: Chat text is sent to Google's unofficial web translation API. It is free and requires no user setup, but Google may limit or change access without notice. Use another provider if it becomes unavailable.
- **`gas` provider**: Chat text is sent to the Google Apps Script web app URL that you configure. Requests are processed through Google's infrastructure. See [Google Apps Script Additional Terms](https://developers.google.com/apps-script/terms) and [Google API Services User Data Policy](https://developers.google.com/terms/api-services-user-data-policy).
- **`openai` provider**: Chat text is sent to the OpenAI API using your API key. See [OpenAI data controls](https://platform.openai.com/docs/guides/your-data/).
- **`custom_llm` provider**: Chat text is sent to the custom Base URL that you configure. Select either OpenResponses (`/responses`) or Chat Completions (`/chat/completions`) format. The API key is optional for local servers. **Reasoning effort** is left at the provider default unless you choose a level; with a reasoning model, **None** skips the thinking step so chat lines translate faster. Choose a level only for models that accept it, because some APIs reject the setting for models that do not reason.
- **`codex` provider**: Uses browser-based OAuth, stores the token locally, and then uses that token to send chat text to OpenAI services. The mod also fetches the available model list from [`https://modelapi.yoima.com/api/codex-models/list`](https://modelapi.yoima.com/api/codex-models/list). No chat content is sent to that model-list endpoint.
- **`gemini` provider**: Chat text is sent to the Gemini API. For Google AI Studio / Gemini API usage, review the provider terms here: [Gemini API Terms](https://ai.google.dev/gemini-api/terms).
- **`deepl` provider**: Chat text is sent to the DeepL API. See [DeepL Privacy Policy](https://www.deepl.com/en/privacy.html).
- **`anthropic` provider**: Chat text is sent to Anthropic services using your API key. See [Anthropic Privacy Policy](https://www.anthropic.com/legal/privacy).
- **`azure` provider**: Chat text is sent to Azure Translator using your API key. See [Data, privacy, and security for Azure Translator](https://learn.microsoft.com/en-us/legal/cognitive-services/translator/data-privacy-security).
- **`google` provider**: Chat text is sent to Google Cloud Translation using your API key. See [Google Cloud Privacy Notice](https://cloud.google.com/terms/cloud-privacy-notice).
- **`translategemma_local` provider**: Chat text is sent only to a local backend running on `127.0.0.1` / `localhost`. During setup, this mod downloads the `llama.cpp` runtime and the TranslateGemma GGUF model from a third-party hosting source configured by the mod.

---


## Developer workflow

Run `./gradlew :fabric:runClientGameTest` to launch the client game tests; screenshots are saved under `fabric/build/run/clientGameTest/screenshots`.

## Source & License

Source code: [GitHub — yoima-jp/Chatglot](https://github.com/yoima-jp/Chatglot)  
License: MIT
