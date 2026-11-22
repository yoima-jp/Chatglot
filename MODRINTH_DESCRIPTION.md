# Chatglot

![Chat translation examples](https://cdn.modrinth.com/data/cached_images/7225369d145f4b9bd970aa38485f37cbfe4782c3.png)

**Chatglot** is a client-side Fabric mod that lets you understand players who speak another language — in **chat and in voice chat**.

- **Voice captions for Simple Voice Chat:** what other players say is transcribed on your PC, translated, and shown above their heads.
- **Chat translation:** one click on `✍`, or automatic, with free translation out of the box.

Client-side only. The server and other players do not need Chatglot.

---

## Voice captions (Simple Voice Chat)

Play with people who speak another language and read what they say as they say it.

![Voice caption above a speaker](https://cdn.modrinth.com/data/f3EHsCRL/images/95730d2ddddb6d0fc677d3a534dd50091e0fe644.png)

- **Captions above the speaker.** The original transcript and its translation float above the player who is talking. Speakers out of view or in a group call appear in the HUD instead. You can also choose above-head only, above-head and HUD, or HUD only.
- **Runs on your PC, free.** The default recognizer is a local speech engine (Whisper, bundled sherpa-onnx runtime). Voice audio never leaves your PC, and no API key is needed. Windows x64, macOS x64/arm64, and Linux x64/arm64 are supported.
- **Only you need it.** Install it on your own client. Other players and the server just need Simple Voice Chat as usual.
- **Built for busy servers.** Several people can talk at once: each speaker is handled in turn, the local engine adds recognizers as needed, and long speeches are split so captions keep up.
- **Choose your model.** Whisper Tiny / Base / Small, SenseVoice (fast for Chinese, English, Japanese, Korean, Cantonese), Parakeet (25 European languages), or Omnilingual (1,600+ languages). Models download only when you press **Download**.
- **Or use an API.** OpenAI-compatible transcription (OpenAI, Groq, self-hosted) or Gemini.

Voice captions are off by default. Turn them on in the **Voice captions** settings tab, which appears when Simple Voice Chat `2.6.19` or later is installed. Captions appear after a speaker pauses, not word by word; accuracy depends on microphones, slang, and names.

---

## Chat translation

- A translate button (`✍`, configurable) on every chat message, or automatic translation
- Works out of the box: the default provider needs no API key, account, or setup
- Show the translation as a new line or replace the original message
- A local cache shows repeated messages instantly
- **Your own messages:** pick an outgoing language in the chat input, preview the translation, and apply it with `Tab` before sending
- **Signs:** aim at a sign and press `G` (rebindable) to translate its visible face
- **Books:** press `G` or **Translate** in a written book, lectern, or writable book to translate the current page; the book itself is never changed

![sign translation](https://cdn.modrinth.com/data/cached_images/00381b805999c86b95ba6cff3256677da0f44de5.png)

Open the settings with `F8` or `/chatglot config`. `/chatglot diagnose` tests the selected provider, and `/chatglot voice status` shows the voice caption state.

---

## Translation providers

| Provider | Requires |
|---|---|
| `default` | Nothing. Google's unofficial free web API (not paid Cloud Translation); it may be limited or changed without notice. |
| `gas` | Your own Google Apps Script web app URL |
| `deepl` | DeepL API key |
| `google` | Google Cloud Translation API key |
| `openai` | OpenAI API key |
| `custom_llm` | Any OpenResponses or Chat Completions endpoint (API key optional for local servers) |
| `gemini` | Gemini API key |
| `anthropic` | Anthropic API key |
| `azure` | Azure Translator API key + region |
| `codex` | Browser OAuth with your ChatGPT plan (one-time, token stored locally) |
| `translategemma_local` | Windows only. Downloads and runs TranslateGemma locally; nothing leaves your PC |

### Recommended providers

- **`default`**: Best for getting started. Free, needs no setup, and supports auto-translate. Because it relies on an unofficial API, Google may rate-limit it during heavy use; switch to another provider if that happens.
- **`gas`**: A free setup with your own Google account. Google Apps Script documents up to `5,000` Translate calls per day for consumer accounts, though quotas can change. See [Apps Script quotas](https://developers.google.com/apps-script/guides/services/quotas).
- **`codex`**: Recommended if you already subscribe to ChatGPT. OpenAI states that Codex is included with ChatGPT Plus, Pro, Business, Edu, and Enterprise plans, with plan-based limits. See [Using Codex with your ChatGPT plan](https://help.openai.com/en/articles/11369540-using-codex-with-your-chatgpt-plan).
- **`azure`**: An official API with a free tier. Azure Translator `F0` includes `2 million` characters free per month according to Microsoft's pricing page. See [Azure Translator pricing](https://azure.microsoft.com/pricing/details/cognitive-services/translator/).
- **`translategemma_local`**: A strong option if your PC has headroom for local inference. After setup it runs over `localhost`, can be fast, and needs no paid API per request.

### TranslateGemma local backend

`translategemma_local` (Windows only) does not run inside the Minecraft JVM. The setup buttons in the settings screen download a prebuilt `llama.cpp` Windows runtime and the `mradermacher/translategemma-4b-it-GGUF` model (`translategemma-4b-it.Q4_K_M.gguf`), then start `llama-server.exe` locally. Files are stored in `config/chatglot/local-backend/`, or `%LOCALAPPDATA%/ChatglotLocal/` when shared settings are enabled. The runtime path, model path, download URL, and shared directory can be overridden in the settings screen.

---

## Requirements

- [Fabric Loader](https://fabricmc.net/) and [Fabric API](https://modrinth.com/mod/fabric-api)
- [ModDeck](https://modrinth.com/mod/mod-deck) (settings screen)
- [Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat) `2.6.19`+ *(optional, for voice captions)*
- [ModMenu](https://modrinth.com/mod/modmenu) *(optional)*

---

## Privacy — what is sent where

Nothing is sent until you translate something, turn on automatic translation, or turn on voice captions.

**Voice captions**
- **Local recognition:** other players' voice audio stays on your PC. Model files are downloaded from Hugging Face only when you press **Download** or run `/chatglot voice model install`.
- **OpenAI-compatible / Gemini recognition:** other players' voice audio is sent to the transcription service you configure.
- Muted players (volume 0) and audio outside voice chat range are never processed.
- With **Translate captions** on, the transcript is sent to your translation provider. The `default` provider is an external Google service even when recognition is local.

**Text** — chat messages, your chat draft (only when you press translate), a sign's visible text, or the current book page (only when you translate it), and the fixed text `Hello` for `/chatglot diagnose`:

| Provider | Sent to |
|---|---|
| `default` | Google's unofficial web translation API (`translate.googleapis.com`, [Google Privacy Policy](https://policies.google.com/privacy)) |
| `gas` | Your Google Apps Script web app ([Apps Script terms](https://developers.google.com/apps-script/terms)) |
| `deepl` | DeepL API ([privacy](https://www.deepl.com/en/privacy.html)) |
| `google` | Google Cloud Translation ([privacy](https://cloud.google.com/terms/cloud-privacy-notice)) |
| `openai` | OpenAI API ([data controls](https://platform.openai.com/docs/guides/your-data/)) |
| `custom_llm` | The base URL you configure |
| `gemini` | Gemini API ([terms](https://ai.google.dev/gemini-api/terms)) |
| `anthropic` | Anthropic API ([privacy](https://www.anthropic.com/legal/privacy)) |
| `azure` | Azure Translator ([data privacy](https://learn.microsoft.com/en-us/legal/cognitive-services/translator/data-privacy-security)) |
| `codex` | OpenAI services with your OAuth token. The model list is fetched from [`modelapi.yoima.com`](https://modelapi.yoima.com/api/codex-models/list); no chat content is sent there |
| `translategemma_local` | Only a local server on `127.0.0.1`. Setup downloads the llama.cpp runtime from GitHub and the model from Hugging Face |

For providers that use your own API key or account, data handling follows your agreement with that provider. Results already in the local cache are shown without sending a request.

**Stored on your PC**
- **Translation cache** (`config/chatglot/translation-cache.json`, on by default): successful translations are reused for the same text, language, and provider settings, and the oldest entries are removed past the limit (5,000 by default). It stores the original text and translations, including chat messages and voice transcripts, in plain text. API keys and other credentials are never stored in it. Clear it with `/chatglot cache clear` or the settings button.
- **Shared settings** (`useSharedAppDataSettings`): when enabled, API keys, the Codex token location, model settings, and TranslateGemma settings are stored in `%LOCALAPPDATA%` so several launch profiles can reuse them. They stay on your PC and are not uploaded because of this option.

---

## Configuration

Everything is available in the settings screen. The config file is `config/chatglot/chatglot.json`; key settings:

- `enabled`, `autoTranslateEnabled`, `provider`
- `targetLanguage` (e.g. `JA`, `EN`, `EN-US`, `ZH-HANS`; defaults to your Minecraft language) and `outgoingTargetLanguage` (default: English)
- `overwriteOriginalWithTranslation`, `appendTranslateButton`, `translateButtonLabel`, `showTranslationPrefix`
- `requestTimeoutSeconds` (`5`–`240`), `maxConcurrentTranslations` (`1`–`16`)
- `useSharedAppDataSettings`, `translationCacheEnabled`, `translationCacheMaxEntries`

---

## Source & license

[GitHub — yoima-jp/Chatglot](https://github.com/yoima-jp/Chatglot) · MIT · Third-party notices (sherpa-onnx, speech models) are in [THIRD_PARTY_NOTICES.md](https://github.com/yoima-jp/Chatglot/blob/master/THIRD_PARTY_NOTICES.md)
