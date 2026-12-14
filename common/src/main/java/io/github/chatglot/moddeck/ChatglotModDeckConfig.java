package io.github.chatglot.moddeck;

import com.yoima.moddeck.api.ConfigDefinition;
import com.yoima.moddeck.api.ConfigRegistry;
import com.yoima.moddeck.api.ConfigRequirement;
import com.yoima.moddeck.api.ConfigScreenApi;
import com.yoima.moddeck.api.ConfigText;
import com.yoima.moddeck.api.option.*;
import io.github.chatglot.ChatglotConstants;
import io.github.chatglot.ChatglotRuntime;
import io.github.chatglot.client.ChatOutput;
import io.github.chatglot.client.MinecraftLanguageCatalog;
import io.github.chatglot.config.ChatglotConfig;
import io.github.chatglot.config.ChatglotStoragePaths;
import io.github.chatglot.localbackend.LocalBackendPaths;
import io.github.chatglot.localbackend.LocalBackendStatus;
import io.github.chatglot.translation.LanguageUtil;
import io.github.chatglot.translation.provider.codex.CodexOAuthService;
import io.github.chatglot.translation.provider.codex.CodexTokenStore;
import io.github.chatglot.util.ExternalLinkOpener;
import io.github.chatglot.voice.local.LocalSpeechModelCatalog;
import io.github.chatglot.voice.VoiceCaptionService;
import net.fabricmc.api.EnvType;
import net.fabricmc.api.Environment;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Declarative ModDeck definition for Chatglot settings.
 *
 * <p>All dynamic behavior that used to live in the Cloth Config screen factory
 * is expressed through ModDeck option callbacks and requirements. The persistent
 * store is intentionally left to {@link ChatglotConfigManager} so existing
 * {@code config/chatglot/chatglot.json} files, shared AppData settings, and
 * sanitize/validation behavior continue to work.</p>
 */
public final class ChatglotModDeckConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(ChatglotModDeckConfig.class);

    // Every language the bundled Whisper encoders accept as a hint, read from the
    // all_language_codes metadata of their ONNX encoders (99 codes, identical in Tiny/Base/Small).
    // "yue" is absent from that table, but LocalSpeechEngine maps it to "zh", so it stays
    // selectable for SenseVoice and for API providers that accept it.
    // Order: Auto first, then the languages this mod has always offered in their existing order so
    // saved settings keep their position, then the rest alphabetically by English display name.
    // The option ids are shared by every locale, so the tail is sorted by the en_us label.
    private static final List<String> VOICE_SPEECH_LANGUAGES = List.of(
        "auto", "en", "ja", "zh", "ko", "yue", "es", "fr", "de", "pt", "ru", "it",
        "nl", "ar", "hi", "tr", "vi", "th", "id", "pl", "uk", "sv", "no", "da", "fi",
        "af", "sq", "am", "hy", "as", "az", "ba", "eu", "be", "bn", "bs", "br", "bg", "my",
        "ca", "hr", "cs", "et", "fo", "gl", "ka", "el", "gu", "ht", "ha", "haw", "he", "hu",
        "is", "jw", "kn", "kk", "km", "lo", "la", "lv", "ln", "lt", "lb", "mk", "mg", "ms",
        "ml", "mt", "mi", "mr", "mn", "ne", "nn", "oc", "ps", "fa", "pa", "ro", "sa", "sr",
        "sn", "sd", "si", "sk", "sl", "so", "su", "sw", "tl", "tg", "ta", "tt", "te", "bo",
        "tk", "ur", "uz", "cy", "yi", "yo"
    );
    private static final List<String> SENSE_VOICE_SPEECH_LANGUAGES = List.of("auto", "zh", "en", "ja", "ko", "yue");

    private static final String DEEPL_API_KEYS_URL = "https://www.deepl.com/ja/your-account/keys";
    private static final String GOOGLE_TRANSLATE_API_KEYS_URL = "https://console.cloud.google.com/apis/credentials";
    private static final String OPENAI_API_KEYS_URL = "https://platform.openai.com/api-keys";
    private static final String GEMINI_API_KEYS_URL = "https://aistudio.google.com/app/apikey";
    private static final String ANTHROPIC_API_KEYS_URL = "https://console.anthropic.com/settings/keys";
    private static final String AZURE_TRANSLATOR_API_KEYS_URL = "https://portal.azure.com";
    private static final String GAS_APPS_SCRIPT_HOME_URL = "https://script.google.com/home/?hl=ja&pli=1";
    private static final String GITHUB_ISSUES_URL = "https://github.com/yoima-jp/Chatglot/issues/new/choose";
    private static final String GAS_SCRIPT_TEMPLATE = """
function doGet(e) {
  return handleRequest(e, "GET");
}

function doPost(e) {
  return handleRequest(e, "POST");
}

function handleRequest(e, method) {
  try {
    var params = getRequestParams(e, method);

    var text = String(params.text || "").trim();
    var target = String(params.target || "").trim();
    var source = String(params.source || "").trim();

    if (!text) {
      return jsonResponse({
        ok: false,
        error: "missing_text",
        message: "The 'text' parameter is required."
      });
    }

    if (!target) {
      return jsonResponse({
        ok: false,
        error: "missing_target",
        message: "The 'target' parameter is required."
      });
    }

    var translatedText = translateText(
      text,
      source,
      target
    );

    return jsonResponse({
      ok: true,
      method: method,
      source: source || "auto",
      target: target,
      originalText: text,
      translatedText: translatedText
    });

  } catch (err) {
    return jsonResponse({
      ok: false,
      error: "internal_error",
      message: "An unexpected error occurred.",
      details: err.message
    });
  }
}


function getRequestParams(e, method) {
  if (method === "GET") {
    return e && e.parameter
      ? e.parameter
      : {};
  }

  if (method === "POST") {
    if (e && e.postData && e.postData.contents) {
      return JSON.parse(e.postData.contents);
    }

    return {};
  }

  return {};
}


function translateText(text, source, target) {
  var protectedTextPattern =
    /\\[\\[CGT_(\\d+)\\]\\]([\\s\\S]*?)\\[\\[\\/CGT_\\1\\]\\]/g;

  var html = "";
  var lastIndex = 0;
  var expectedIds = {};
  var match;

  while ((match = protectedTextPattern.exec(text)) !== null) {
    html += escapeHtml(
      text.substring(lastIndex, match.index)
    );

    var id = match[1];
    var protectedText = match[2];

    expectedIds[id] = true;

    html +=
      '<span data-cgt-id="' + id + '">' +
      escapeHtml(protectedText) +
      '</span>';

    lastIndex = protectedTextPattern.lastIndex;
  }

  html += escapeHtml(text.substring(lastIndex));

  var translatedHtml = LanguageApp.translate(
    html,
    source,
    target,
    {
      contentType: "html"
    }
  );

  // Without Chatglot markers, return before scanning translated HTML for marker
  // spans so literal HTML-looking chat text cannot be mistaken for metadata.
  if (Object.keys(expectedIds).length === 0) {
    return decodeHtml(translatedHtml);
  }

  var foundIds = {};

  translatedHtml = translatedHtml.replace(
    /<span\\b[^>]*data-cgt-id\\s*=\\s*["'](\\d+)["'][^>]*>([\\s\\S]*?)<\\/span>/gi,
    function(_, id, content) {
      foundIds[id] = true;

      // Keep the span content encoded until every marker has been restored.
      // Decoding here and again after replacement would turn literal chat text
      // such as "&amp;" or "&#65;" into different characters.
      return (
        "[[CGT_" + id + "]]" +
        content +
        "[[/CGT_" + id + "]]"
      );
    }
  );

  var expectedIdList = Object.keys(expectedIds);

  for (var i = 0; i < expectedIdList.length; i++) {
    var expectedId = expectedIdList[i];

    if (!foundIds[expectedId]) {
      throw new Error(
        "CGT_" + expectedId + " was lost during translation."
      );
    }
  }

  // Whitespace inserted between translated spans may be required by the target
  // language, so preserve it and decode the complete result exactly once.
  return decodeHtml(translatedHtml);
}


function escapeHtml(text) {
  return String(text)
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;")
    .replace(/'/g, "&#39;");
}


function decodeHtml(text) {
  return String(text)
    .replace(/&#x([0-9a-fA-F]+);/g, function(_, hex) {
      var codePoint = parseInt(hex, 16);

      return validCodePoint(codePoint)
        ? String.fromCodePoint(codePoint)
        : _;
    })
    .replace(/&#([0-9]+);/g, function(_, decimal) {
      var codePoint = parseInt(decimal, 10);

      return validCodePoint(codePoint)
        ? String.fromCodePoint(codePoint)
        : _;
    })
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&apos;/g, "'")
    .replace(/&lt;/g, "<")
    .replace(/&gt;/g, ">")
    .replace(/&amp;/g, "&");
}


function validCodePoint(codePoint) {
  return (
    codePoint >= 0 &&
    codePoint <= 0x10ffff &&
    !(codePoint >= 0xd800 && codePoint <= 0xdfff)
  );
}


function jsonResponse(data) {
  return ContentService
    .createTextOutput(JSON.stringify(data))
    .setMimeType(ContentService.MimeType.JSON);
}
    """;

    private static volatile Component localBackendStatusMessage = Component.empty();
    private static volatile String lastLocalBackendChatMessage = "";
    private static volatile VoiceModelDownloadAction activeVoiceModelDownload;
    private static VoiceCaptionDrafts pendingVoiceCaptionDrafts;
    private static final AtomicLong voiceModelStatusWatchGeneration = new AtomicLong();

    // ModDeck option IDs must match [a-z0-9_.-]. Keep them stable so existing
    // storage/JSON keys and presets do not move unexpectedly.
    private static final String CAT_GENERAL = "general";
    private static final String CAT_GAS = "gas";
    private static final String CAT_DEEPL = "deepl";
    private static final String CAT_GOOGLE = "google";
    private static final String CAT_CODEX = "codex";
    private static final String CAT_OPENAI = "openai";
    private static final String CAT_CUSTOM_LLM = "custom_llm";
    private static final String CAT_GEMINI = "gemini";
    private static final String CAT_ANTHROPIC = "anthropic";
    private static final String CAT_TRANSLATEGEMMA = "translategemma_local";
    private static final String CAT_AZURE = "azure";
    private static final String CAT_VOICE_CAPTIONS = "voice_captions";
    private static final String CAT_SUPPORT = "support";

    // Categories used only inside the advanced subcategory screen.
    private static final String CAT_ADVANCED = "advanced";

    private ChatglotModDeckConfig() {
    }

    /**
     * Registers the Chatglot ModDeck config definition.
     *
     * <p>During normal gameplay the definition is registered exactly once by
     * {@link io.github.chatglot.fabric.ChatglotFabricClient}. Test code may call this method
     * multiple times with different runtimes; the package-private
     * {@link ConfigRegistry#clearForTests()} resets the registry between runs.</p>
     */
    public static void register() {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();

        pendingVoiceCaptionDrafts = null;
        ConfigDefinition definition = buildMainDefinition(runtime, config, null);
        ConfigScreenApi.register(definition);
    }

    /**
     * Registers the definition once the client resources are ready.
     *
     * <p>The Minecraft language catalog is incomplete during early client initialization,
     * so callers that open a screen should use this guard after startup rather than taking
     * a language snapshot from {@code onInitializeClient()}.</p>
     */
    public static void registerIfAbsent() {
        if (ConfigRegistry.get(ChatglotConstants.MOD_ID).isEmpty()) {
            register();
        }
    }

    /** Rebuilds runtime-dependent choices immediately before opening the screen. */
    public static void refreshRegistration() {
        Screen screenBeingReplaced = currentScreen();
        VoiceModelSnapshot snapshot = registerMainDefinition();
        watchVoiceModelStatusAfterScreenOpens(snapshot, screenBeingReplaced);
    }

    private static VoiceModelSnapshot registerMainDefinition() {
        ChatglotRuntime runtime = ChatglotRuntime.get();
        ChatglotConfig config = runtime.configManager().get();
        var statusAtBuild = runtime.voiceCaptionService().localSpeechModelStatus(config.voiceLocalModelId);
        VoiceCaptionDrafts voiceDrafts = pendingVoiceCaptionDrafts;
        pendingVoiceCaptionDrafts = null;
        ConfigScreenApi.registerOrReplace(buildMainDefinition(runtime, config, voiceDrafts));
        return new VoiceModelSnapshot(runtime, config, config.voiceLocalModelId, statusAtBuild);
    }

    private static ConfigDefinition buildMainDefinition(
        ChatglotRuntime runtime,
        ChatglotConfig config,
        VoiceCaptionDrafts voiceDrafts
    ) {
        // Collect Minecraft language choices once at build time. Choices are a
        // snapshot; if the player changes language while the screen is open,
        // closing and reopening the screen refreshes them.
        List<MinecraftLanguageOption> languageOptions = collectLanguageOptions(Minecraft.getInstance());
        LOGGER.info("Building ModDeck config with {} Minecraft language choices.", languageOptions.size());
        MinecraftLanguageOption defaultLanguageOption = createDefaultLanguageOption(
            resolveCurrentLanguageOption(Minecraft.getInstance(), languageOptions));
        List<MinecraftLanguageOption> selectableLanguageOptions = prependDefaultOption(defaultLanguageOption, languageOptions);

        List<String> selectableCodexModels = collectModelOptions(
            runtime.codexModelCatalogService().getCachedModels(),
            config.codexModel,
            ChatglotConfig.CODEX_DEFAULT_MODEL
        );
        List<String> selectableOpenAiModels = collectModelOptions(
            runtime.openAiModelCatalogService().getCachedModels(),
            config.openaiModel,
            ChatglotConfig.OPENAI_DEFAULT_MODEL
        );
        List<String> selectableGeminiModels = collectModelOptions(
            runtime.geminiModelCatalogService().getCachedModels(),
            config.geminiModel,
            ChatglotConfig.GEMINI_DEFAULT_MODEL
        );
        List<String> selectableAnthropicModels = collectModelOptions(
            runtime.anthropicModelCatalogService().getCachedModels(),
            config.anthropicModel,
            ChatglotConfig.ANTHROPIC_DEFAULT_MODEL
        );
        List<String> selectableTranslateGemmaModels = collectModelOptions(
            List.of("translategemma:4b", "translategemma:12b", "translategemma:27b"),
            config.localModelAlias,
            ChatglotConfig.LOCAL_BACKEND_DEFAULT_MODEL_ALIAS
        );

        // General category options
        BooleanOption enabled = booleanOption("enabled", "chatglot.config.enabled", config.enabled);
        SelectorOption<ProviderOption> provider = selectorOption(
            "provider",
            "chatglot.config.provider",
            ProviderOption.fromConfigValue(config.provider),
            List.of(ProviderOption.values()),
            new ProviderCodec(),
            value -> ConfigText.translatable("chatglot.config.provider." + value.name().toLowerCase(Locale.ROOT))
        );
        SelectorOption<MinecraftLanguageOption> targetLanguage = selectorOption(
            "target_language",
            "chatglot.config.target_language",
            resolveSelectedLanguageOption(
                selectableLanguageOptions,
                resolveCurrentLanguageOption(Minecraft.getInstance(), languageOptions),
                defaultLanguageOption,
                config.targetLanguage
            ),
            selectableLanguageOptions,
            new LanguageOptionCodec(),
            MinecraftLanguageOption::labelText
        );
        SelectorOption<MinecraftLanguageOption> outgoingTargetLanguage = selectorOption(
            "outgoing_target_language",
            "chatglot.config.outgoing_target_language",
            resolveOutgoingTargetLanguageOption(
                languageOptions,
                resolveCurrentLanguageOption(Minecraft.getInstance(), languageOptions),
                config.outgoingTargetLanguage
            ),
            languageOptions,
            new LanguageOptionCodec(),
            MinecraftLanguageOption::labelText
        );
        BooleanOption appendButton = booleanOption("append_button", "chatglot.config.append_button", config.appendTranslateButton);
        StringOption buttonLabel = stringOption(
            "button_label",
            "chatglot.config.button_label",
            config.translateButtonLabel,
            32
        );
        BooleanOption autoTranslate = booleanOption("auto_translate", "chatglot.config.auto_translate", config.autoTranslateEnabled);
        BooleanOption overwriteOriginal = booleanOption(
            "overwrite_translation",
            "chatglot.config.overwrite_translation",
            config.overwriteOriginalWithTranslation
        );
        BooleanOption showTranslationPrefix = booleanOption(
            "show_translation_prefix",
            "chatglot.config.show_translation_prefix",
            config.showTranslationPrefix
        );
        BooleanOption preserveSpeakerPrefix = booleanOption(
            "preserve_leading_speaker_prefix",
            "chatglot.config.preserve_leading_speaker_prefix",
            config.preserveLeadingSpeakerPrefix
        );
        BooleanOption preserveTextStyles = new BooleanOption(
            "preserve_text_styles",
            ConfigText.translatable("chatglot.config.preserve_text_styles"),
            ConfigText.translatable("chatglot.config.preserve_text_styles.description"),
            config.preserveTextStyles
        );
        BooleanOption showBookTranslateButton = new BooleanOption(
            "show_book_translate_button",
            ConfigText.translatable("chatglot.config.show_book_translate_button"),
            ConfigText.translatable("chatglot.config.show_book_translate_button.description"),
            config.showBookTranslateButton
        );
        BooleanOption useSharedAppData = booleanOption(
            "use_shared_appdata_settings",
            "chatglot.config.use_shared_appdata_settings",
            config.useSharedAppDataSettings
        );
        IntegerOption requestTimeout = integerOption(
            "request_timeout",
            "chatglot.config.request_timeout",
            config.requestTimeoutSeconds,
            5,
            240,
            1
        );
        IntegerOption maxConcurrent = integerOption(
            "max_concurrent_translations",
            "chatglot.config.max_concurrent_translations",
            config.maxConcurrentTranslations,
            1,
            16,
            1
        );
        BooleanOption translationCacheEnabled = booleanOption(
            "translation_cache_enabled",
            "chatglot.config.translation_cache_enabled",
            config.translationCacheEnabled
        );
        IntegerOption translationCacheMaxEntries = integerOption(
            "translation_cache_max_entries",
            "chatglot.config.translation_cache_max_entries",
            config.translationCacheMaxEntries,
            ChatglotConfig.TRANSLATION_CACHE_MIN_ENTRIES,
            ChatglotConfig.TRANSLATION_CACHE_MAX_ENTRIES,
            100
        );

        provider.onChanged(value -> config.provider = value.id());

        autoTranslate.onChanged(value -> {
            config.autoTranslateEnabledWhenSupported = value;
            config.autoTranslateEnabled = value;
        });

        // Provider-specific options
        StringOption deeplKey = stringOption("deepl_key", "chatglot.config.deepl_key", config.deeplApiKey, 256);
        BooleanOption deeplFree = booleanOption("deepl_free", "chatglot.config.deepl_free", config.deeplUseFreeApi);
        StringOption googleKey = stringOption("google_key", "chatglot.config.google_key", config.googleTranslateApiKey, 256);
        StringOption gasUrl = stringOption("gas_webapp_url", "chatglot.config.gas_webapp_url", config.gasWebAppUrl, 512);
        StringOption codexTokenFile = stringOption("codex_token", "chatglot.config.codex_token", config.codexTokenFile, 512);
        SelectorOption<String> codexModel = selectorOption(
            "codex_model",
            "chatglot.config.codex_model",
            resolveModelFromInput(config.codexModel, selectableCodexModels, ChatglotConfig.CODEX_DEFAULT_MODEL),
            selectableCodexModels,
            stringCodec(),
            ConfigText::literal
        );
        SelectorOption<CodexReasoningOption> codexEffort = selectorOption(
            "codex_effort",
            "chatglot.config.codex_effort",
            CodexReasoningOption.fromConfigValue(config.codexReasoningEffort),
            List.of(CodexReasoningOption.values()),
            new EnumCodec<>(CodexReasoningOption.class),
            value -> ConfigText.translatable("chatglot.config.codex_effort." + value.name().toLowerCase(Locale.ROOT))
        );
        StringOption codexSummary = stringOption("codex_summary", "chatglot.config.codex_summary", config.codexReasoningSummary, 64);
        StringOption openaiKey = stringOption("openai_key", "chatglot.config.openai_key", config.openaiApiKey, 256);
        SelectorOption<String> openaiModel = selectorOption(
            "openai_model",
            "chatglot.config.openai_model",
            resolveModelFromInput(config.openaiModel, selectableOpenAiModels, ChatglotConfig.OPENAI_DEFAULT_MODEL),
            selectableOpenAiModels,
            stringCodec(),
            ConfigText::literal
        );
        StringOption customBaseUrl = stringOption(
            "openai_compatible_base_url",
            "chatglot.config.openai_compatible_base_url",
            config.openaiCompatibleBaseUrl,
            512
        );
        SelectorOption<OpenAiCompatibleProtocolOption> customProtocol = selectorOption(
            "openai_compatible_protocol",
            "chatglot.config.openai_compatible_protocol",
            OpenAiCompatibleProtocolOption.fromConfigValue(config.openaiCompatibleProtocol),
            List.of(OpenAiCompatibleProtocolOption.values()),
            new EnumCodec<>(OpenAiCompatibleProtocolOption.class),
            value -> ConfigText.translatable("chatglot.config.openai_compatible_protocol." + value.name().toLowerCase(Locale.ROOT))
        );
        StringOption customKey = stringOption("openai_compatible_key", "chatglot.config.openai_compatible_key", config.openaiCompatibleApiKey, 256);
        StringOption customModel = stringOption("openai_compatible_model", "chatglot.config.openai_compatible_model", config.openaiCompatibleModel, 128);
        SelectorOption<OpenAiCompatibleReasoningOption> customReasoning = selectorOption(
            "openai_compatible_reasoning_effort",
            "chatglot.config.openai_compatible_reasoning_effort",
            OpenAiCompatibleReasoningOption.fromConfigValue(config.openaiCompatibleReasoningEffort),
            List.of(OpenAiCompatibleReasoningOption.values()),
            new EnumCodec<>(OpenAiCompatibleReasoningOption.class),
            value -> ConfigText.translatable("chatglot.config.openai_compatible_reasoning_effort." + value.name().toLowerCase(Locale.ROOT))
        );
        StringOption geminiKey = stringOption("gemini_key", "chatglot.config.gemini_key", config.geminiApiKey, 256);
        SelectorOption<String> geminiModel = selectorOption(
            "gemini_model",
            "chatglot.config.gemini_model",
            resolveModelFromInput(config.geminiModel, selectableGeminiModels, ChatglotConfig.GEMINI_DEFAULT_MODEL),
            selectableGeminiModels,
            stringCodec(),
            ConfigText::literal
        );
        StringOption anthropicKey = stringOption("anthropic_key", "chatglot.config.anthropic_key", config.anthropicApiKey, 256);
        SelectorOption<String> anthropicModel = selectorOption(
            "anthropic_model",
            "chatglot.config.anthropic_model",
            resolveModelFromInput(config.anthropicModel, selectableAnthropicModels, ChatglotConfig.ANTHROPIC_DEFAULT_MODEL),
            selectableAnthropicModels,
            stringCodec(),
            ConfigText::literal
        );
        StringOption azureKey = stringOption("azure_key", "chatglot.config.azure_key", config.azureTranslatorApiKey, 256);
        StringOption azureRegion = stringOption("azure_region", "chatglot.config.azure_region", config.azureTranslatorRegion, 64);
        StringOption azureEndpoint = stringOption("azure_endpoint", "chatglot.config.azure_endpoint", config.azureTranslatorEndpoint, 512);

        // TranslateGemma local backend options
        StringOption localBaseUrl = stringOption("local_backend_base_url", "chatglot.config.local_backend_base_url", config.localBackendBaseUrl, 512);
        IntegerOption localPort = integerOption(
            "local_backend_port",
            "chatglot.config.local_backend_port",
            config.localBackendPort,
            1024,
            65535,
            1
        );
        StringOption localSharedDir = stringOption("local_backend_shared_dir", "chatglot.config.local_backend_shared_dir", config.localBackendSharedDirectory, 512);
        StringOption localCommand = stringOption("local_backend_command", "chatglot.config.local_backend_command", config.localBackendCommand, 512);
        StringOption localModelPath = stringOption("local_backend_model_path", "chatglot.config.local_backend_model_path", config.localModelPath, 512);
        SelectorOption<String> localModelAlias = selectorOption(
            "local_backend_model_alias",
            "chatglot.config.local_backend_model_alias",
            resolveModelFromInput(config.localModelAlias, selectableTranslateGemmaModels, ChatglotConfig.LOCAL_BACKEND_DEFAULT_MODEL_ALIAS),
            selectableTranslateGemmaModels,
            stringCodec(),
            ConfigText::literal
        );
        boolean voiceCaptionsEnabledValue = voiceDrafts == null
            ? config.voiceCaptionsEnabled
            : voiceDrafts.captionsEnabled();
        String voiceRecognitionProviderValue = voiceDrafts == null
            ? config.voiceRecognitionProvider
            : voiceDrafts.recognitionProvider();
        String voiceLocalModelIdValue = voiceDrafts == null
            ? config.voiceLocalModelId
            : voiceDrafts.localModelId();
        String voiceSpeechLanguageValue = voiceDrafts == null
            ? config.voiceSpeechLanguage
            : voiceDrafts.speechLanguage();
        BooleanOption voiceCaptionsEnabled = booleanOption(
            "voice_captions_enabled", "chatglot.config.voice.enabled", voiceCaptionsEnabledValue
        );
        SelectorOption<String> voiceRecognitionProvider = selectorOption(
            "voice_recognition_provider",
            "chatglot.config.voice.provider",
            voiceRecognitionProviderValue,
            List.of("local", "openai_compatible", "gemini"),
            stringCodec(),
            value -> ConfigText.translatable("chatglot.config.voice.provider." + value)
        );
        List<String> selectableVoiceLocalModels = new ArrayList<>();
        selectableVoiceLocalModels.add("");
        LocalSpeechModelCatalog.models().forEach(model -> selectableVoiceLocalModels.add(model.id()));
        SelectorOption<String> voiceLocalModelId = selectorOption(
            "voice_local_model_id",
            "chatglot.config.voice.local_model",
            selectableVoiceLocalModels.contains(voiceLocalModelIdValue) ? voiceLocalModelIdValue : "",
            selectableVoiceLocalModels,
            stringCodec(),
            ChatglotModDeckConfig::voiceModelOptionLabel
        );
        SelectorOption<Integer> voiceLocalMaxEngines = selectorOption(
            "voice_local_max_engines",
            "chatglot.config.voice.max_engines",
            voiceDrafts == null ? config.voiceLocalMaxEngines : voiceDrafts.localMaxEngines(),
            List.of(0, 1, 2, 3, 4),
            new IntegerCodec(),
            value -> value == 0
                ? ConfigText.translatable("chatglot.config.voice.max_engines.auto")
                : ConfigText.literal(Integer.toString(value))
        );
        List<String> selectableVoiceSpeechLanguages = collectVoiceSpeechLanguages(
            voiceRecognitionProviderValue, voiceLocalModelIdValue, voiceSpeechLanguageValue
        );
        SelectorOption<String> voiceSpeechLanguage = selectorOption(
            "voice_speech_language",
            "chatglot.config.voice.speech_language",
            selectableVoiceSpeechLanguages.contains(voiceSpeechLanguageValue) ? voiceSpeechLanguageValue : "auto",
            selectableVoiceSpeechLanguages,
            stringCodec(),
            ChatglotModDeckConfig::voiceSpeechLanguageOptionLabel
        );
        StringOption voiceApiBaseUrl = stringOption(
            "voice_api_base_url", "chatglot.config.voice.api_base_url",
            voiceDrafts == null ? config.voiceApiBaseUrl : voiceDrafts.apiBaseUrl(), 512
        );
        StringOption voiceApiKey = stringOption(
            "voice_api_key", "chatglot.config.voice.api_key",
            voiceDrafts == null ? config.voiceApiKey : voiceDrafts.apiKey(), 256
        );
        StringOption voiceApiModel = stringOption(
            "voice_api_model", "chatglot.config.voice.api_model",
            voiceDrafts == null ? config.voiceApiModel : voiceDrafts.apiModel(), 128
        );
        StringOption voiceGeminiModel = stringOption(
            "voice_gemini_model", "chatglot.config.voice.gemini_model",
            voiceDrafts == null ? config.voiceGeminiModel : voiceDrafts.geminiModel(), 128
        );
        SelectorOption<String> voiceCaptionDisplay = selectorOption(
            "voice_caption_display",
            "chatglot.config.voice.display",
            voiceDrafts == null ? config.voiceCaptionDisplay : voiceDrafts.display(),
            List.of("above_head", "above_head_only", "above_head_and_hud", "hud_only"),
            stringCodec(),
            value -> ConfigText.translatable("chatglot.config.voice.display." + value)
        );
        IntegerOption voiceCaptionDuration = integerOption(
            "voice_caption_duration", "chatglot.config.voice.duration",
            voiceDrafts == null ? config.voiceCaptionDurationSeconds : voiceDrafts.durationSeconds(), 2, 20, 1
        );
        BooleanOption voiceShowOriginal = booleanOption(
            "voice_show_original", "chatglot.config.voice.show_original",
            voiceDrafts == null ? config.voiceShowOriginal : voiceDrafts.showOriginal()
        );
        BooleanOption voiceTranslate = booleanOption(
            "voice_translate", "chatglot.config.voice.translate",
            voiceDrafts == null ? config.voiceTranslate : voiceDrafts.translate()
        );

        voiceCaptionsEnabled.onChanged(value -> {
            config.voiceCaptionsEnabled = value;
            configureVoiceCaptions(runtime, config);
        });
        voiceRecognitionProvider.onChanged(value -> {
            config.voiceRecognitionProvider = value;
            configureVoiceCaptions(runtime, config);
            refreshVoiceSettingsScreen();
        });
        voiceLocalModelId.onChanged(value -> {
            config.voiceLocalModelId = value;
            configureVoiceCaptions(runtime, config);
            refreshVoiceSettingsScreen();
        });

        ConfigDefinition.Builder definition = ConfigDefinition.builder(ChatglotConstants.MOD_ID)
            // The Mod Deck context already communicates that this is a settings screen. Keep the
            // header to the product name and omit a description that would repeat nearby UI.
            .title("Chatglot")
            .onSave(() -> save(runtime, config))
            .categoryKey(CAT_GENERAL, "chatglot.config.category.general")
            .addOption(enabled)
            .addOption(provider)
            .descriptionEntry("provider_notice", ConfigText.translatable("chatglot.config.provider_notice"))
            .addOption(targetLanguage)
            .addOption(outgoingTargetLanguage)
            .addOption(appendButton)
            .addOption(buttonLabel)
            .addOption(autoTranslate)
            .addOption(overwriteOriginal)
            .addOption(showTranslationPrefix)
            .addOption(preserveSpeakerPrefix)
            .addOption(preserveTextStyles)
            .addOption(showBookTranslateButton)
            .addOption(useSharedAppData)
            .addOption(requestTimeout)
            .addOption(maxConcurrent)
            .addOption(translationCacheEnabled)
            .addOption(translationCacheMaxEntries)
            .buttonOption(
                "translation_cache_clear",
                ConfigText.translatable("chatglot.config.translation_cache_clear"),
                ConfigText.empty(),
                ConfigText.translatable("chatglot.config.translation_cache_clear"),
                () -> clearTranslationCache(runtime)
            );

        // Without Simple Voice Chat, Chatglot cannot receive player audio; showing these settings would only confuse users.
        // Omitting this category leaves any saved voice-caption values untouched.
        if (runtime.isSimpleVoiceChatAvailable()) {
            appendVoiceCaptionCategory(
                definition, runtime, config, voiceCaptionsEnabled, voiceRecognitionProvider, voiceLocalModelId,
                voiceLocalMaxEngines, voiceSpeechLanguage, voiceApiBaseUrl, voiceApiKey, voiceApiModel,
                voiceGeminiModel, voiceCaptionDisplay, voiceCaptionDuration, voiceShowOriginal, voiceTranslate
            );
        }

        return definition
            .categoryKey(CAT_GAS, "chatglot.config.category.provider.gas")
            .addOption(gasUrl)
            .buttonOption("gas_copy_script", ConfigText.translatable("chatglot.config.gas_copy_script"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.gas_copy_script"),
                () -> copyGasScriptTemplate(Minecraft.getInstance()))
            .buttonOption("gas_open_apps_script", ConfigText.translatable("chatglot.config.gas_open_apps_script"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.gas_open_apps_script"),
                () -> openExternalUrl(GAS_APPS_SCRIPT_HOME_URL))
            .descriptionEntry("gas_step1", ConfigText.translatable("chatglot.config.guide.gas.step1"))
            .descriptionEntry("gas_step2", ConfigText.translatable("chatglot.config.guide.gas.step2"))
            .descriptionEntry("gas_step3", ConfigText.translatable("chatglot.config.guide.gas.step3"))
            .descriptionEntry("gas_step4", ConfigText.translatable("chatglot.config.guide.gas.step4"))
            .descriptionEntry("gas_step5", ConfigText.translatable("chatglot.config.guide.gas.step5"))
            .descriptionEntry("gas_step6", ConfigText.translatable("chatglot.config.guide.gas.step6"))
            .descriptionEntry("gas_step7", ConfigText.translatable("chatglot.config.guide.gas.step7"))
            .categoryKey(CAT_DEEPL, "chatglot.config.category.provider.deepl")
            .addOption(deeplKey)
            .buttonOption("deepl_get_api_key", ConfigText.translatable("chatglot.config.deepl_get_api_key"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.deepl_get_api_key"),
                () -> openExternalUrl(DEEPL_API_KEYS_URL))
            .addOption(deeplFree)
            .categoryKey(CAT_GOOGLE, "chatglot.config.category.provider.google")
            .addOption(googleKey)
            .buttonOption("google_get_api_key", ConfigText.translatable("chatglot.config.google_get_api_key"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.google_get_api_key"),
                () -> openExternalUrl(GOOGLE_TRANSLATE_API_KEYS_URL))
            .categoryKey(CAT_CODEX, "chatglot.config.category.provider.codex")
            .addOption(codexTokenFile)
            .addOption(codexModel)
            .buttonOption("codex_auth_start", ConfigText.translatable("chatglot.config.codex_auth_start"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.codex_auth_start"),
                () -> startCodexAuthFlow(runtime, config))
            .buttonOption("codex_model_refresh", ConfigText.translatable("chatglot.config.codex_model_refresh"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.codex_model_refresh"),
                () -> refreshCodexModelList(runtime))
            .addOption(codexEffort)
            .addOption(codexSummary)
            .categoryKey(CAT_OPENAI, "chatglot.config.category.provider.openai")
            .addOption(openaiKey)
            .buttonOption("openai_get_api_key", ConfigText.translatable("chatglot.config.openai_get_api_key"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.openai_get_api_key"),
                () -> openExternalUrl(OPENAI_API_KEYS_URL))
            .addOption(openaiModel)
            .buttonOption("openai_model_refresh", ConfigText.translatable("chatglot.config.openai_model_refresh"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.openai_model_refresh"),
                () -> refreshOpenAiModelList(runtime, config))
            .categoryKey(CAT_CUSTOM_LLM, "chatglot.config.category.provider.custom_llm")
            .addOption(customBaseUrl)
            .addOption(customProtocol)
            .addOption(customKey)
            .addOption(customModel)
            .addOption(customReasoning)
            .categoryKey(CAT_GEMINI, "chatglot.config.category.provider.gemini")
            .addOption(geminiKey)
            .buttonOption("gemini_get_api_key", ConfigText.translatable("chatglot.config.gemini_get_api_key"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.gemini_get_api_key"),
                () -> openExternalUrl(GEMINI_API_KEYS_URL))
            .addOption(geminiModel)
            .buttonOption("gemini_model_refresh", ConfigText.translatable("chatglot.config.gemini_model_refresh"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.gemini_model_refresh"),
                () -> refreshGeminiModelList(runtime, config))
            .categoryKey(CAT_ANTHROPIC, "chatglot.config.category.provider.anthropic")
            .addOption(anthropicKey)
            .buttonOption("anthropic_get_api_key", ConfigText.translatable("chatglot.config.anthropic_get_api_key"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.anthropic_get_api_key"),
                () -> openExternalUrl(ANTHROPIC_API_KEYS_URL))
            .addOption(anthropicModel)
            .buttonOption("anthropic_model_refresh", ConfigText.translatable("chatglot.config.anthropic_model_refresh"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.anthropic_model_refresh"),
                () -> refreshAnthropicModelList(runtime, config))
            .categoryKey(CAT_TRANSLATEGEMMA, "chatglot.config.category.provider.translategemma_local")
            .buttonOption("local_backend_download_all", ConfigText.translatable("chatglot.config.local_backend_download_all"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.local_backend_download_all"),
                () -> downloadAllAndStartLocalBackend(runtime, config))
            .buttonOption("local_backend_advanced", ConfigText.translatable("chatglot.config.local_backend_advanced"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.local_backend_advanced"),
                () -> openAdvancedScreen(runtime, config, currentScreen()))
            .descriptionEntry("local_backend_windows_only", ConfigText.translatable("chatglot.config.local_backend_windows_only"))
            .descriptionEntry("local_backend_setup_notice", ConfigText.translatable("chatglot.config.local_backend_setup_notice"))
            .descriptionEntry("local_backend_save_notice", ConfigText.translatable("chatglot.config.local_backend_save_notice"))
            .addOption(localBaseUrl)
            .addOption(localPort)
            .addOption(localSharedDir)
            .addOption(localCommand)
            .addOption(localModelPath)
            .addOption(localModelAlias)
            .descriptionEntry("local_backend_resolved_url", resolvedUrlText(config))
            .descriptionEntry("local_backend_resolved_shared_dir", resolvedSharedDirText(runtime, config))
            .descriptionEntry("local_backend_resolved_model_path", resolvedModelPathText(runtime, config))
            .descriptionEntry("local_backend_log_file", resolvedLogFileText(runtime, config))
            .categoryKey(CAT_AZURE, "chatglot.config.category.provider.azure")
            .addOption(azureKey)
            .buttonOption("azure_get_api_key", ConfigText.translatable("chatglot.config.azure_get_api_key"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.azure_get_api_key"),
                () -> openExternalUrl(AZURE_TRANSLATOR_API_KEYS_URL))
            .addOption(azureRegion)
            .addOption(azureEndpoint)
            .categoryKey(CAT_SUPPORT, "chatglot.config.category.support")
            .descriptionEntry("support_issue_notice", ConfigText.translatable("chatglot.config.support.issue_notice"))
            .buttonOption("support_report_issue", ConfigText.translatable("chatglot.config.support.report_issue"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.support.report_issue"),
                () -> openExternalUrl(GITHUB_ISSUES_URL))
            .build();
    }

    private static void appendVoiceCaptionCategory(
        ConfigDefinition.Builder definition,
        ChatglotRuntime runtime,
        ChatglotConfig config,
        BooleanOption voiceCaptionsEnabled,
        SelectorOption<String> voiceRecognitionProvider,
        SelectorOption<String> voiceLocalModelId,
        SelectorOption<Integer> voiceLocalMaxEngines,
        SelectorOption<String> voiceSpeechLanguage,
        StringOption voiceApiBaseUrl,
        StringOption voiceApiKey,
        StringOption voiceApiModel,
        StringOption voiceGeminiModel,
        SelectorOption<String> voiceCaptionDisplay,
        IntegerOption voiceCaptionDuration,
        BooleanOption voiceShowOriginal,
        BooleanOption voiceTranslate
    ) {
        ConfigRequirement voiceEnabled = ConfigRequirement.isTrue(voiceCaptionsEnabled);
        ConfigRequirement localProvider = ConfigRequirement.isValue(voiceRecognitionProvider, "local");
        ConfigRequirement openAiProvider = ConfigRequirement.isValue(voiceRecognitionProvider, "openai_compatible");
        ConfigRequirement geminiProvider = ConfigRequirement.isValue(voiceRecognitionProvider, "gemini");
        ConfigRequirement apiProvider = ConfigRequirement.any(openAiProvider, geminiProvider);
        ConfigRequirement speechLanguageDisplayed = ConfigRequirement.any(
            apiProvider,
            ConfigRequirement.all(
                localProvider,
                // Omnilingual CTC and NeMo transducers expose no language-hint input in
                // sherpa-onnx, so the row would have no effect for them.
                ConfigRequirement.not(ConfigRequirement.any(
                    ConfigRequirement.isValue(voiceLocalModelId, "omnilingual-300m"),
                    ConfigRequirement.isValue(voiceLocalModelId, "parakeet-tdt-0.6b-v3")
                ))
            )
        );
        ConfigRequirement modelInstalled = () -> {
            String modelId = voiceLocalModelId.draftValue();
            return modelId != null && !modelId.isBlank()
                && runtime.voiceCaptionService().isLocalSpeechModelInstalled(modelId);
        };
        ConfigRequirement modelNotInstalled = () -> {
            String modelId = voiceLocalModelId.draftValue();
            return modelId != null && !modelId.isBlank()
                && !runtime.voiceCaptionService().isLocalSpeechModelInstalled(modelId);
        };

        voiceRecognitionProvider.enabledWhen(voiceEnabled);

        // Descriptions and buttons are ConfigOptions too, so they can share the same live requirements.
        // This keeps provider rows reactive without rebuilding the category or moving the scroll position.
        definition.categoryKey(CAT_VOICE_CAPTIONS, "chatglot.config.category.voice")
            .addOption(voiceCaptionsEnabled)
            .addOption(voiceRecognitionProvider)
            .addOption(new DescriptionOption("voice_privacy_cache", ConfigText.translatable("chatglot.config.voice.privacy.cache"))
                .enabledWhen(voiceEnabled))
            .addOption(new DescriptionOption("voice_privacy_transcripts", ConfigText.translatable("chatglot.config.voice.privacy.transcripts"))
                .enabledWhen(voiceEnabled))
            .addOption(new DescriptionOption("voice_privacy_audio_local", ConfigText.translatable("chatglot.config.voice.privacy.audio_local"))
                .displayedWhen(localProvider)
                .enabledWhen(voiceEnabled))
            .addOption(new DescriptionOption("voice_privacy_audio_remote", ConfigText.translatable("chatglot.config.voice.privacy.audio_remote"))
                .displayedWhen(apiProvider)
                .enabledWhen(voiceEnabled))
            .addOption(voiceLocalModelId
                .displayedWhen(localProvider)
                .enabledWhen(voiceEnabled))
            .addOption(new DescriptionOption("voice_local_model_hint", voiceModelDetailsText(config.voiceLocalModelId))
                .displayedWhen(localProvider)
                .enabledWhen(voiceEnabled))
            .addOption(new DescriptionOption("voice_local_model_status", voiceModelStatusText(runtime, config))
                .displayedWhen(localProvider)
                .enabledWhen(voiceEnabled))
            .addOption(new ButtonOption(
                "voice_local_model_download",
                ConfigText.empty(),
                ConfigText.empty(),
                voiceModelDownloadButtonName(runtime, config),
                () -> downloadVoiceModel(runtime, config)
            ).displayedWhen(ConfigRequirement.all(localProvider, modelNotInstalled))
                .enabledWhen(voiceEnabled))
            .addOption(new ButtonOption(
                "voice_local_model_delete",
                ConfigText.empty(),
                ConfigText.empty(),
                ConfigText.translatable("chatglot.config.voice.local_model.delete"),
                () -> deleteVoiceModel(runtime, config)
            ).displayedWhen(ConfigRequirement.all(localProvider, modelInstalled))
                .enabledWhen(voiceEnabled))
            // The pool size is local-only: the API providers already run one request per speaker.
            .addOption(voiceLocalMaxEngines
                .displayedWhen(localProvider)
                .enabledWhen(voiceEnabled))
            .addOption(new DescriptionOption(
                "voice_local_max_engines_hint",
                ConfigText.translatable("chatglot.config.voice.max_engines.hint")
            ).displayedWhen(localProvider)
                .enabledWhen(voiceEnabled))
            .addOption(voiceApiBaseUrl
                .displayedWhen(openAiProvider)
                .enabledWhen(voiceEnabled))
            .addOption(voiceApiKey
                .displayedWhen(openAiProvider)
                .enabledWhen(voiceEnabled))
            .addOption(voiceApiModel
                .displayedWhen(openAiProvider)
                .enabledWhen(voiceEnabled))
            .addOption(voiceGeminiModel
                .displayedWhen(geminiProvider)
                .enabledWhen(voiceEnabled))
            .addOption(new DescriptionOption(
                "voice_gemini_key_note",
                ConfigText.translatable("chatglot.config.voice.gemini_key_note")
            ).displayedWhen(geminiProvider)
                .enabledWhen(voiceEnabled))
            .addOption(voiceSpeechLanguage
                .displayedWhen(speechLanguageDisplayed)
                .enabledWhen(voiceEnabled))
            .addOption(voiceCaptionDisplay.enabledWhen(voiceEnabled))
            .addOption(voiceCaptionDuration.enabledWhen(voiceEnabled))
            .addOption(voiceTranslate.enabledWhen(voiceEnabled))
            .addOption(voiceShowOriginal.enabledWhen(ConfigRequirement.all(
                voiceEnabled, ConfigRequirement.isTrue(voiceTranslate)
            )));
    }

    private static ConfigDefinition buildAdvancedDefinition(ChatglotRuntime runtime, ChatglotConfig config) {
        return ConfigDefinition.builder(ChatglotConstants.MOD_ID + ".advanced")
            .titleKey("chatglot.config.local_backend_advanced")
            .descriptionKey("chatglot.config.local_backend_advanced_notice")
            .categoryKey(CAT_ADVANCED, "chatglot.config.category.provider.translategemma_local")
            .buttonOption("local_backend_setup", ConfigText.translatable("chatglot.config.local_backend_setup"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.local_backend_setup"),
                () -> setupLocalBackend(runtime, config))
            .buttonOption("local_backend_download_model", ConfigText.translatable("chatglot.config.local_backend_download_model"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.local_backend_download_model"),
                () -> downloadLocalModel(runtime, config))
            .buttonOption("local_backend_reinstall_model", ConfigText.translatable("chatglot.config.local_backend_reinstall_model"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.local_backend_reinstall_model"),
                () -> reinstallLocalModel(runtime, config))
            .buttonOption("local_backend_status", ConfigText.translatable("chatglot.config.local_backend_status"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.local_backend_status"),
                () -> checkLocalBackendStatus(runtime, config))
            .buttonOption("local_backend_open_log", ConfigText.translatable("chatglot.config.local_backend_open_log"),
                ConfigText.empty(), ConfigText.translatable("chatglot.config.local_backend_open_log"),
                () -> openLocalBackendLog(config))
            .descriptionEntry("local_backend_advanced_notice", ConfigText.translatable("chatglot.config.local_backend_advanced_notice"))
            .build();
    }

    private static void openAdvancedScreen(ChatglotRuntime runtime, ChatglotConfig config, Screen parent) {
        Minecraft client = Minecraft.getInstance();
        if (client == null) {
            return;
        }
        ConfigDefinition advanced = buildAdvancedDefinition(runtime, config);
        // The advanced screen reuses the same category IDs; register under a secondary mod ID
        // so it appears as an independent screen while still being reachable from buttons.
        ConfigScreenApi.register(advanced);
        // com.yoima.moddeck.api.ModDeckApi lives in ModDeck's client source set and is only
        // available in the fabric module. Delegate screen navigation through the fabric module
        // so the common module can stay platform/screen-agnostic.
        ChatglotModDeckScreenOpener.open(advanced.modId(), parent);
    }

    private static void save(ChatglotRuntime runtime, ChatglotConfig config) {
        // Commit all draft values back to the ChatglotConfig instance before the
        // existing persistence/validation layer takes over.
        ConfigDefinition definition = ConfigRegistry.get(ChatglotConstants.MOD_ID)
            .orElseThrow(() -> new IllegalStateException("Chatglot config definition is not registered"));

        // Map draft values back to the config object. Because the definition was
        // constructed from the live config object, we walk the options directly.
        for (com.yoima.moddeck.api.ConfigCategory category : definition.categories()) {
            for (ConfigOption<?> option : category.options()) {
                applyOptionToConfig(option, config);
            }
        }

        config.sanitize();
        runtime.configManager().save();
        config = runtime.configManager().get();
        runtime.voiceCaptionService().configure(
            config, LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage)
        );
        runtime.translationCache().setMaxEntries(config.translationCacheMaxEntries);
        runtime.localBackendManager().applyConfiguredBackendPolicyAsync(config);
    }

    private static void applyOptionToConfig(ConfigOption<?> option, ChatglotConfig config) {
        Object draft = option.draftValue();
        switch (option.id()) {
            case "enabled" -> config.enabled = (Boolean) draft;
            case "provider" -> config.provider = ((ProviderOption) draft).id();
            case "target_language" -> config.targetLanguage = toStoredTargetLanguage(((MinecraftLanguageOption) draft).code());
            case "outgoing_target_language" -> config.outgoingTargetLanguage = toStoredTargetLanguage(((MinecraftLanguageOption) draft).code());
            case "append_button" -> config.appendTranslateButton = (Boolean) draft;
            case "button_label" -> config.translateButtonLabel = (String) draft;
            case "auto_translate" -> config.autoTranslateEnabled = (Boolean) draft;
            case "overwrite_translation" -> config.overwriteOriginalWithTranslation = (Boolean) draft;
            case "show_translation_prefix" -> config.showTranslationPrefix = (Boolean) draft;
            case "preserve_leading_speaker_prefix" -> config.preserveLeadingSpeakerPrefix = (Boolean) draft;
            case "preserve_text_styles" -> config.preserveTextStyles = (Boolean) draft;
            case "show_book_translate_button" -> config.showBookTranslateButton = (Boolean) draft;
            case "use_shared_appdata_settings" -> config.useSharedAppDataSettings = (Boolean) draft;
            case "request_timeout" -> config.requestTimeoutSeconds = (Integer) draft;
            case "max_concurrent_translations" -> config.maxConcurrentTranslations = (Integer) draft;
            case "translation_cache_enabled" -> config.translationCacheEnabled = (Boolean) draft;
            case "translation_cache_max_entries" -> config.translationCacheMaxEntries = (Integer) draft;
            case "voice_captions_enabled" -> config.voiceCaptionsEnabled = (Boolean) draft;
            case "voice_recognition_provider" -> config.voiceRecognitionProvider = (String) draft;
            case "voice_local_model_id" -> config.voiceLocalModelId = (String) draft;
            case "voice_local_max_engines" -> config.voiceLocalMaxEngines = (Integer) draft;
            case "voice_speech_language" -> config.voiceSpeechLanguage = (String) draft;
            case "voice_api_base_url" -> config.voiceApiBaseUrl = (String) draft;
            case "voice_api_key" -> config.voiceApiKey = (String) draft;
            case "voice_api_model" -> config.voiceApiModel = (String) draft;
            case "voice_gemini_model" -> config.voiceGeminiModel = (String) draft;
            case "voice_caption_display" -> config.voiceCaptionDisplay = (String) draft;
            case "voice_caption_duration" -> config.voiceCaptionDurationSeconds = (Integer) draft;
            case "voice_show_original" -> config.voiceShowOriginal = (Boolean) draft;
            case "voice_translate" -> config.voiceTranslate = (Boolean) draft;
            case "deepl_key" -> config.deeplApiKey = (String) draft;
            case "deepl_free" -> config.deeplUseFreeApi = (Boolean) draft;
            case "google_key" -> config.googleTranslateApiKey = (String) draft;
            case "gas_webapp_url" -> config.gasWebAppUrl = (String) draft;
            case "codex_token" -> config.codexTokenFile = (String) draft;
            case "codex_model" -> config.codexModel = normalizeModelValue((String) draft);
            case "codex_effort" -> config.codexReasoningEffort = ((CodexReasoningOption) draft).apiValue();
            case "codex_summary" -> config.codexReasoningSummary = (String) draft;
            case "openai_key" -> config.openaiApiKey = (String) draft;
            case "openai_model" -> config.openaiModel = normalizeModelValue((String) draft);
            case "openai_compatible_base_url" -> config.openaiCompatibleBaseUrl = (String) draft;
            case "openai_compatible_protocol" -> config.openaiCompatibleProtocol = ((OpenAiCompatibleProtocolOption) draft).id();
            case "openai_compatible_key" -> config.openaiCompatibleApiKey = (String) draft;
            case "openai_compatible_model" -> config.openaiCompatibleModel = (String) draft;
            case "openai_compatible_reasoning_effort" -> config.openaiCompatibleReasoningEffort = ((OpenAiCompatibleReasoningOption) draft).id();
            case "gemini_key" -> config.geminiApiKey = (String) draft;
            case "gemini_model" -> config.geminiModel = normalizeModelValue((String) draft);
            case "anthropic_key" -> config.anthropicApiKey = (String) draft;
            case "anthropic_model" -> config.anthropicModel = normalizeModelValue((String) draft);
            case "azure_key" -> config.azureTranslatorApiKey = (String) draft;
            case "azure_region" -> config.azureTranslatorRegion = (String) draft;
            case "azure_endpoint" -> config.azureTranslatorEndpoint = (String) draft;
            case "local_backend_base_url" -> config.localBackendBaseUrl = (String) draft;
            case "local_backend_port" -> config.localBackendPort = (Integer) draft;
            case "local_backend_shared_dir" -> config.localBackendSharedDirectory = (String) draft;
            case "local_backend_command" -> config.localBackendCommand = (String) draft;
            case "local_backend_model_path" -> config.localModelPath = (String) draft;
            case "local_backend_model_alias" -> config.localModelAlias = normalizeModelValue((String) draft);
            default -> {
                // Non-persistent entries and action buttons do not need mapping.
            }
        }
    }

    private static void startCodexAuthFlow(ChatglotRuntime runtime, ChatglotConfig config) {
        Minecraft client = Minecraft.getInstance();
        ChatOutput.post(Component.translatable("chatglot.config.codex_auth_starting"));

        Thread authThread = new Thread(() -> {
            try {
                Path tokenFile = resolveCodexTokenFile(runtime, config);
                new CodexOAuthService().authenticateInBrowser(tokenFile);
                try {
                    if (new CodexTokenStore().read(tokenFile) != null) {
                        runtime.codexModelCatalogService().refreshModels();
                    }
                } catch (Exception e) {
                    LOGGER.warn("Codex auth succeeded but model refresh failed: {}", e.getMessage());
                }
                client.execute(() -> {
                    ChatOutput.post(Component.translatable("chatglot.config.codex_auth_start.success", tokenFile.toString()));
                    refreshScreen();
                });
            } catch (Exception e) {
                LOGGER.warn("Failed to complete Codex OAuth flow: {}", e.getMessage());
                if (e instanceof CodexOAuthService.SupersededAuthorizationException) {
                    return;
                }
                client.execute(() -> {
                    ChatOutput.post(Component.translatable("chatglot.config.codex_auth_start.failed", e.getMessage()));
                });
            }
        }, "chatglot-codex-auth");
        authThread.setDaemon(true);
        authThread.start();
    }

    private static Path resolveCodexTokenFile(ChatglotRuntime runtime, ChatglotConfig config) {
        if (config.codexTokenFile != null && !config.codexTokenFile.isBlank()) {
            return Path.of(config.codexTokenFile.trim());
        }
        return ChatglotStoragePaths.resolveDefaultCodexTokenFile(config, runtime.configDir());
    }

    private static void refreshCodexModelList(ChatglotRuntime runtime) {
        Minecraft client = Minecraft.getInstance();
        try {
            List<String> refreshed = runtime.codexModelCatalogService().refreshModels();
            LOGGER.info("Refreshed Codex model list from remote API. count={}", refreshed.size());
            ChatOutput.post(Component.translatable("chatglot.config.codex_model_refresh.success", Integer.toString(refreshed.size())));
            refreshScreen();
        } catch (Exception e) {
            LOGGER.warn("Failed to refresh Codex model list: {}", e.getMessage());
            ChatOutput.post(Component.translatable("chatglot.config.codex_model_refresh.failed", e.getMessage()));
        }
    }

    private static void refreshOpenAiModelList(ChatglotRuntime runtime, ChatglotConfig config) {
        Minecraft client = Minecraft.getInstance();
        try {
            List<String> refreshed = runtime.openAiModelCatalogService().refreshModels(config.openaiApiKey, config.requestTimeoutSeconds);
            LOGGER.info("Refreshed OpenAI model list from remote API. count={}", refreshed.size());
            ChatOutput.post(Component.translatable("chatglot.config.openai_model_refresh.success", Integer.toString(refreshed.size())));
            refreshScreen();
        } catch (Exception e) {
            LOGGER.warn("Failed to refresh OpenAI model list: {}", e.getMessage());
            ChatOutput.post(Component.translatable("chatglot.config.openai_model_refresh.failed", e.getMessage()));
        }
    }

    private static void refreshGeminiModelList(ChatglotRuntime runtime, ChatglotConfig config) {
        Minecraft client = Minecraft.getInstance();
        try {
            List<String> refreshed = runtime.geminiModelCatalogService().refreshModels(config.geminiApiKey, config.requestTimeoutSeconds);
            LOGGER.info("Refreshed Gemini model list from remote API. count={}", refreshed.size());
            ChatOutput.post(Component.translatable("chatglot.config.gemini_model_refresh.success", Integer.toString(refreshed.size())));
            refreshScreen();
        } catch (Exception e) {
            LOGGER.warn("Failed to refresh Gemini model list: {}", e.getMessage());
            ChatOutput.post(Component.translatable("chatglot.config.gemini_model_refresh.failed", e.getMessage()));
        }
    }

    private static void refreshAnthropicModelList(ChatglotRuntime runtime, ChatglotConfig config) {
        Minecraft client = Minecraft.getInstance();
        try {
            List<String> refreshed = runtime.anthropicModelCatalogService().refreshModels(
                config.anthropicApiKey,
                config.requestTimeoutSeconds
            );
            LOGGER.info("Refreshed Anthropic model list from remote API. count={}", refreshed.size());
            ChatOutput.post(Component.translatable("chatglot.config.anthropic_model_refresh.success", Integer.toString(refreshed.size())));
            refreshScreen();
        } catch (Exception e) {
            LOGGER.warn("Failed to refresh Anthropic model list: {}", e.getMessage());
            ChatOutput.post(Component.translatable("chatglot.config.anthropic_model_refresh.failed", e.getMessage()));
        }
    }

    private static ConfigText voiceModelOptionLabel(String modelId) {
        if (modelId == null || modelId.isBlank()) {
            return ConfigText.translatable("chatglot.config.voice.local_model.none");
        }
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
        if (model == null) {
            return ConfigText.literal(modelId);
        }
        String shortName = switch (model.id()) {
            case "whisper-tiny" -> "Whisper Tiny";
            case "whisper-base" -> "Whisper Base";
            case "whisper-small" -> "Whisper Small";
            case "sense-voice-small" -> "SenseVoice Small";
            case "omnilingual-300m" -> "Omnilingual 300M";
            case "parakeet-tdt-0.6b-v3" -> "Parakeet TDT 0.6B";
            default -> model.displayName().replaceFirst("\\s*\\([^)]*\\)$", "");
        };
        return ConfigText.literal(shortName);
    }

    private static ConfigText voiceSpeechLanguageOptionLabel(String languageCode) {
        if (VOICE_SPEECH_LANGUAGES.contains(languageCode)) {
            return ConfigText.translatable("chatglot.config.voice.speech_language." + languageCode);
        }
        return ConfigText.literal(languageCode);
    }

    private static List<String> collectVoiceSpeechLanguages(
        String recognitionProvider,
        String modelId,
        String configuredLanguage
    ) {
        List<String> languages = new ArrayList<>("local".equals(recognitionProvider) && "sense-voice-small".equals(modelId)
            ? SENSE_VOICE_SPEECH_LANGUAGES
            : VOICE_SPEECH_LANGUAGES);
        if (configuredLanguage != null
            && configuredLanguage.matches("[a-z]{2,3}([-_][a-zA-Z0-9]{2,8})?")
            && !languages.contains(configuredLanguage)) {
            // Preserve sanitizer-valid legacy values in the selector rather than replacing them with auto.
            languages.add(configuredLanguage);
        }
        return languages;
    }

    private static ConfigText voiceModelDetailsText(String modelId) {
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
        if (model == null) {
            return ConfigText.translatable("chatglot.config.voice.local_model.hint");
        }
        String hint = Component.translatable("chatglot.config.voice.local_model.hint." + model.id()).getString();
        String languages = Component.translatable("chatglot.config.voice.local_model.languages." + model.id()).getString();
        return ConfigText.literal(hint + " · " + languages);
    }

    private static ConfigText voiceModelStatusText(ChatglotRuntime runtime, ChatglotConfig config) {
        String modelId = config.voiceLocalModelId;
        var status = runtime.voiceCaptionService().localSpeechModelStatus(modelId);
        Component message = switch (status.state()) {
            case NOT_SELECTED -> Component.translatable("chatglot.config.voice.local_model.status.not_selected");
            case NOT_INSTALLED -> {
                LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
                if (model == null) {
                    yield Component.translatable("chatglot.config.voice.local_model.status.not_installed_unknown");
                }
                yield Component.translatable(
                    "chatglot.config.voice.local_model.status.not_installed",
                    formatVoiceModelSize(model.approximateDownloadBytes())
                );
            }
            case DOWNLOADING -> Component.translatable(
                "chatglot.config.voice.local_model.status.downloading", status.progressPercent()
            );
            case INSTALLED -> Component.translatable("chatglot.config.voice.local_model.status.installed");
            case LOADING -> Component.translatable("chatglot.config.voice.local_model.status.loading");
            case READY -> Component.translatable("chatglot.config.voice.local_model.status.ready");
            case UNAVAILABLE -> Component.translatable(
                "chatglot.config.voice.local_model.status.unavailable", status.reason()
            );
        };
        return ConfigText.literal(message.getString());
    }

    private static ConfigText voiceModelDownloadButtonName(ChatglotRuntime runtime, ChatglotConfig config) {
        String modelId = config.voiceLocalModelId;
        VoiceModelDownloadAction active = activeVoiceModelDownload;
        if (active != null && active.modelId.equals(modelId)) {
            return ConfigText.translatable("chatglot.config.voice.local_model.cancel");
        }
        var status = runtime.voiceCaptionService().localSpeechModelStatus(modelId);
        if (status.state() == VoiceCaptionService.LocalModelState.DOWNLOADING) {
            return ConfigText.translatable("chatglot.config.voice.local_model.cancel");
        }
        return ConfigText.translatable("chatglot.config.voice.local_model.download");
    }

    private static String formatVoiceModelSize(long bytes) {
        long mib = Math.max(1, Math.round(bytes / (1024.0 * 1024.0)));
        return mib + " MiB";
    }

    private static void configureVoiceCaptions(ChatglotRuntime runtime, ChatglotConfig config) {
        runtime.voiceCaptionService().configure(
            config,
            LanguageUtil.resolveConfiguredTargetLanguage(config.targetLanguage)
        );
    }

    private static void refreshVoiceSettingsScreen() {
        voiceModelStatusWatchGeneration.incrementAndGet();
        refreshScreen();
    }

    /**
     * @param screenBeingReplaced the screen an opener is about to replace, or {@code null} after an
     *     in-place refresh. ModDeck 0.2.0 refreshes by rebuilding the same screen instance, so only
     *     an open (not a refresh) can be recognized by the active screen changing.
     */
    private static void watchVoiceModelStatusAfterScreenOpens(VoiceModelSnapshot snapshot, Screen screenBeingReplaced) {
        ChatglotRuntime runtime = snapshot.runtime();
        ChatglotConfig config = snapshot.config();
        String modelId = snapshot.modelId();
        VoiceCaptionService.LocalSpeechStatus statusAtBuild = snapshot.statusAtBuild();
        if (!isVoiceLocalModelActive(config, modelId)) {
            voiceModelStatusWatchGeneration.incrementAndGet();
            return;
        }
        Minecraft client = Minecraft.getInstance();
        long watchGeneration = voiceModelStatusWatchGeneration.incrementAndGet();
        // An opener registers just before it replaces the screen. Defer until the new screen is active,
        // then monitor the engine without blocking Minecraft's client thread.
        client.execute(() -> {
            Screen openedScreen = currentScreen();
            if (openedScreen == null || openedScreen == screenBeingReplaced
                || watchGeneration != voiceModelStatusWatchGeneration.get()
                || !isVoiceLocalModelActive(config, modelId)) {
                return;
            }
            VoiceCaptionService.LocalSpeechStatus currentStatus = runtime.voiceCaptionService()
                .localSpeechModelStatus(modelId);
            if (!currentStatus.equals(statusAtBuild)) {
                refreshScreen();
                return;
            }
            if (currentStatus.state() == VoiceCaptionService.LocalModelState.LOADING) {
                watchVoiceModelStatus(runtime, config, modelId, openedScreen.getClass(), watchGeneration);
            }
        });
    }

    private static boolean isVoiceLocalModelActive(ChatglotConfig config, String modelId) {
        return config != null && config.enabled && config.voiceCaptionsEnabled
            && "local".equals(config.voiceRecognitionProvider)
            && Objects.equals(config.voiceLocalModelId, modelId);
    }

    private static void watchVoiceModelStatus(
        ChatglotRuntime runtime,
        ChatglotConfig config,
        String modelId,
        Class<?> screenType,
        long watchGeneration
    ) {
        Minecraft client = Minecraft.getInstance();
        Thread watcher = new Thread(() -> {
            while (watchGeneration == voiceModelStatusWatchGeneration.get()) {
                VoiceCaptionService.LocalSpeechStatus status = runtime.voiceCaptionService()
                    .localSpeechModelStatus(modelId);
                if (status.state() != VoiceCaptionService.LocalModelState.LOADING) {
                    client.execute(() -> {
                        Screen screen = currentScreen();
                        if (watchGeneration == voiceModelStatusWatchGeneration.get()
                            && isVoiceLocalModelActive(config, modelId)
                            && screen != null && screen.getClass() == screenType) {
                            refreshScreen();
                        }
                    });
                    return;
                }
                try {
                    Thread.sleep(150);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "chatglot-voice-model-status");
        watcher.setDaemon(true);
        watcher.start();
    }

    private static void downloadVoiceModel(ChatglotRuntime runtime, ChatglotConfig config) {
        String modelId = config.voiceLocalModelId;
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
        if (model == null) {
            ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.select_first"));
            return;
        }
        VoiceModelDownloadAction active = activeVoiceModelDownload;
        if (active != null) {
            if (active.modelId.equals(modelId)) {
                active.cancelled.set(true);
                ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.cancelling"));
            } else {
                ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.download_busy"));
            }
            return;
        }
        var status = runtime.voiceCaptionService().localSpeechModelStatus(modelId);
        if (status.state() == VoiceCaptionService.LocalModelState.DOWNLOADING) {
            ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.download_busy"));
            return;
        }
        if (runtime.voiceCaptionService().isLocalSpeechModelInstalled(modelId)) {
            ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.already_installed"));
            return;
        }

        Minecraft client = Minecraft.getInstance();
        VoiceModelDownloadAction action = new VoiceModelDownloadAction(modelId);
        activeVoiceModelDownload = action;
        ChatOutput.post(Component.translatable(
            "chatglot.config.voice.local_model.download_started",
            model.displayName(),
            formatVoiceModelSize(model.approximateDownloadBytes())
        ));
        refreshScreen();
        Thread worker = new Thread(() -> {
            try {
                runtime.voiceCaptionService().installLocalSpeechModel(modelId, progress -> {
                    int percent = runtime.voiceCaptionService().localSpeechModelStatus(modelId).progressPercent();
                    int step = percent / 5 * 5;
                    if (step >= action.lastRefreshedPercent.get() + 5 && action.lastRefreshedPercent.getAndSet(step) < step) {
                        client.execute(() -> {
                            if (activeVoiceModelDownload == action) {
                                refreshScreen();
                            }
                        });
                    }
                }, action.cancelled::get);
                client.execute(() -> {
                    if (activeVoiceModelDownload == action) {
                        activeVoiceModelDownload = null;
                    }
                    ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.download_complete", model.displayName()));
                    refreshScreen();
                });
            } catch (CancellationException cancelled) {
                client.execute(() -> {
                    if (activeVoiceModelDownload == action) {
                        activeVoiceModelDownload = null;
                    }
                    ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.download_cancelled"));
                    refreshScreen();
                });
            } catch (Exception error) {
                LOGGER.warn("Failed to install local voice model {}: {}", modelId, error.getMessage());
                client.execute(() -> {
                    if (activeVoiceModelDownload == action) {
                        activeVoiceModelDownload = null;
                    }
                    ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.download_failed", error.getMessage()));
                    refreshScreen();
                });
            }
        }, "chatglot-voice-model-download");
        worker.setDaemon(true);
        worker.start();
    }

    private static void deleteVoiceModel(ChatglotRuntime runtime, ChatglotConfig config) {
        String modelId = config.voiceLocalModelId;
        LocalSpeechModelCatalog.Model model = LocalSpeechModelCatalog.find(modelId).orElse(null);
        if (model == null) {
            ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.select_first"));
            return;
        }
        Minecraft client = Minecraft.getInstance();
        Thread worker = new Thread(() -> {
            try {
                runtime.voiceCaptionService().deleteLocalSpeechModel(modelId);
                client.execute(() -> {
                    ChatOutput.post(Component.translatable("chatglot.config.voice.local_model.delete_complete", model.displayName()));
                    refreshScreen();
                });
            } catch (Exception error) {
                LOGGER.warn("Failed to delete local voice model {}: {}", modelId, error.getMessage());
                client.execute(() -> ChatOutput.post(
                    Component.translatable("chatglot.config.voice.local_model.delete_failed", error.getMessage())
                ));
            }
        }, "chatglot-voice-model-delete");
        worker.setDaemon(true);
        worker.start();
    }

    private static final class VoiceModelDownloadAction {
        private final String modelId;
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicInteger lastRefreshedPercent = new AtomicInteger(-5);

        private VoiceModelDownloadAction(String modelId) {
            this.modelId = modelId;
        }
    }

    private static void setupLocalBackend(ChatglotRuntime runtime, ChatglotConfig config) {
        runLocalBackendAction(runtime, config,
            progress -> runtime.localBackendManager().downloadRuntime(config, progress), "setup", true);
    }

    private static void downloadAllAndStartLocalBackend(ChatglotRuntime runtime, ChatglotConfig config) {
        runLocalBackendAction(runtime, config,
            progress -> runtime.localBackendManager().downloadAllAndStart(config, progress), "download-all", true);
    }

    private static void downloadLocalModel(ChatglotRuntime runtime, ChatglotConfig config) {
        runLocalBackendAction(runtime, config,
            progress -> runtime.localBackendManager().downloadModel(config, progress), "download", true);
    }

    private static void reinstallLocalModel(ChatglotRuntime runtime, ChatglotConfig config) {
        runLocalBackendAction(runtime, config,
            progress -> runtime.localBackendManager().reinstallModel(config, progress), "reinstall", true);
    }

    private static void checkLocalBackendStatus(ChatglotRuntime runtime, ChatglotConfig config) {
        runLocalBackendAction(runtime, config,
            progress -> runtime.localBackendManager().checkStatus(config), "status", false);
    }

    private static void openLocalBackendLog(ChatglotConfig config) {
        try {
            Path logFile = LocalBackendPaths.logFile(LocalBackendPaths.resolveSharedRoot(config, ChatglotRuntime.get().configDir()));
            java.nio.file.Files.createDirectories(logFile.getParent());
            ExternalLinkOpener.openFile(logFile);
        } catch (Exception e) {
            LOGGER.warn("Failed to open local backend log: {}", e.getMessage());
            ChatOutput.post(
                Component.translatable("chatglot.config.local_backend_status_message",
                    Component.literal("Failed to open log: " + e.getMessage())));
        }
    }

    private static void openExternalUrl(String url) {
        try {
            ExternalLinkOpener.openUrl(url);
        } catch (IOException error) {
            LOGGER.warn("Failed to open external URL: {}", url, error);
        }
    }

    private static void clearTranslationCache(ChatglotRuntime runtime) {
        runtime.translationCache().clear();
        ChatOutput.post(Component.translatable("chatglot.config.translation_cache_cleared"));
    }

    private interface LocalBackendAction {
        LocalBackendStatus run(java.util.function.Consumer<Component> progressListener) throws Exception;
    }

    private static void runLocalBackendAction(
        ChatglotRuntime runtime,
        ChatglotConfig config,
        LocalBackendAction action,
        String actionName,
        boolean suspendAutoTranslate
    ) {
        Minecraft client = Minecraft.getInstance();
        updateLocalBackendProgress(client, Component.translatable("chatglot.local_backend.action_started", actionName), true);
        Thread worker = new Thread(() -> {
            java.util.function.Consumer<Component> progressListener = message ->
                updateLocalBackendProgress(client, message, true);
            boolean previousAutoTranslateEnabled = config.autoTranslateEnabled;
            boolean previousAutoTranslateEnabledWhenSupported = config.autoTranslateEnabledWhenSupported;
            try {
                if (suspendAutoTranslate) {
                    config.autoTranslateEnabled = false;
                    config.autoTranslateEnabledWhenSupported = false;
                    runtime.configManager().save();
                    progressListener.accept(io.github.chatglot.localbackend.LocalBackendTexts.autoTranslateTemporarilyDisabled());
                }
                config.sanitize();
                runtime.configManager().save();
                LocalBackendStatus status = action.run(progressListener);
                localBackendStatusMessage = status.message();
                if (suspendAutoTranslate) {
                    restoreAutoTranslate(runtime, config, previousAutoTranslateEnabled, previousAutoTranslateEnabledWhenSupported);
                }
                client.execute(() -> {
                    ChatOutput.post(Component.translatable("chatglot.config.local_backend_status_message", localBackendStatusMessage));
                    refreshScreen();
                });
            } catch (Exception e) {
                if (suspendAutoTranslate) {
                    restoreAutoTranslate(runtime, config, previousAutoTranslateEnabled, previousAutoTranslateEnabledWhenSupported);
                }
                localBackendStatusMessage = Component.translatable("chatglot.local_backend.action_failed", actionName, e.getMessage());
                LOGGER.warn("Failed local TranslateGemma {}: {}", actionName, e.getMessage());
                client.execute(() -> {
                    ChatOutput.post(Component.translatable("chatglot.config.local_backend_status_message", localBackendStatusMessage));
                    refreshScreen();
                });
            }
        }, "chatglot-local-backend-" + actionName);
        worker.setDaemon(true);
        worker.start();
    }

    private static void restoreAutoTranslate(
        ChatglotRuntime runtime,
        ChatglotConfig config,
        boolean previousAutoTranslateEnabled,
        boolean previousAutoTranslateEnabledWhenSupported
    ) {
        config.autoTranslateEnabled = previousAutoTranslateEnabled;
        config.autoTranslateEnabledWhenSupported = previousAutoTranslateEnabledWhenSupported;
        config.sanitize();
        runtime.configManager().save();
    }

    private static void updateLocalBackendProgress(Minecraft client, Component message, boolean sendChatMessage) {
        localBackendStatusMessage = message;
        if (client == null) {
            return;
        }
        client.execute(() -> {
            String plain = message.getString();
            if (sendChatMessage && client.player != null && !plain.equals(lastLocalBackendChatMessage)) {
                lastLocalBackendChatMessage = plain;
                ChatOutput.post(localBackendStatusMessage);
            }
            refreshScreen();
        });
    }

    private static Screen currentScreen() {
        Minecraft client = Minecraft.getInstance();
        return client != null ? client.gui.screen() : null;
    }

    private static VoiceCaptionDrafts captureVoiceCaptionDrafts() {
        ConfigDefinition definition = ConfigRegistry.get(ChatglotConstants.MOD_ID).orElse(null);
        if (definition == null || definition.option(CAT_VOICE_CAPTIONS, "voice_recognition_provider").isEmpty()) {
            return null;
        }
        return new VoiceCaptionDrafts(
            voiceDraftValue(definition, "voice_captions_enabled", Boolean.class),
            voiceDraftValue(definition, "voice_recognition_provider", String.class),
            voiceDraftValue(definition, "voice_local_model_id", String.class),
            voiceDraftValue(definition, "voice_local_max_engines", Integer.class),
            voiceDraftValue(definition, "voice_speech_language", String.class),
            voiceDraftValue(definition, "voice_api_base_url", String.class),
            voiceDraftValue(definition, "voice_api_key", String.class),
            voiceDraftValue(definition, "voice_api_model", String.class),
            voiceDraftValue(definition, "voice_gemini_model", String.class),
            voiceDraftValue(definition, "voice_caption_display", String.class),
            voiceDraftValue(definition, "voice_caption_duration", Integer.class),
            voiceDraftValue(definition, "voice_show_original", Boolean.class),
            voiceDraftValue(definition, "voice_translate", Boolean.class)
        );
    }

    private static <T> T voiceDraftValue(ConfigDefinition definition, String optionId, Class<T> type) {
        Object draft = definition.option(CAT_VOICE_CAPTIONS, optionId)
            .map(option -> option.draftValue())
            .orElse(null);
        return type.cast(draft);
    }

    private static void refreshScreen() {
        Minecraft client = Minecraft.getInstance();
        if (client == null || client.gui == null) {
            return;
        }
        // Model downloads and catalog requests finish on worker threads. The refresh result is only
        // meaningful on the render thread (see ChatglotModDeckScreenOpener.Refresher), and the draft
        // capture below must read the same definition the screen is showing.
        if (!client.isSameThread()) {
            client.execute(ChatglotModDeckConfig::refreshScreen);
            return;
        }
        ConfigDefinition previous = ConfigRegistry.get(ChatglotConstants.MOD_ID).orElse(null);
        if (previous == null) {
            return;
        }
        // Rebuilding the definition replaces every option instance, so carry voice drafts into the next one.
        pendingVoiceCaptionDrafts = captureVoiceCaptionDrafts();
        VoiceModelSnapshot snapshot = registerMainDefinition();
        // ModDeck has no public query for the screen's selected mod, so the refresh itself is the
        // check. The advanced screen is not refreshed: it only holds buttons and reports through chat.
        if (!ChatglotModDeckScreenOpener.refresh(ChatglotConstants.MOD_ID)) {
            // The settings are closed or another mod is selected. Restore the previous definition so
            // drafts captured above do not reappear when ModDeck's sidebar reopens Chatglot later;
            // Chatglot's own openers rebuild the definition from the saved config anyway.
            ConfigScreenApi.registerOrReplace(previous);
            return;
        }
        watchVoiceModelStatusAfterScreenOpens(snapshot, null);
    }

    private record VoiceModelSnapshot(
        ChatglotRuntime runtime,
        ChatglotConfig config,
        String modelId,
        VoiceCaptionService.LocalSpeechStatus statusAtBuild
    ) {
    }

    private record VoiceCaptionDrafts(
        boolean captionsEnabled,
        String recognitionProvider,
        String localModelId,
        int localMaxEngines,
        String speechLanguage,
        String apiBaseUrl,
        String apiKey,
        String apiModel,
        String geminiModel,
        String display,
        int durationSeconds,
        boolean showOriginal,
        boolean translate
    ) {
    }

    private static void copyGasScriptTemplate(Minecraft client) {
        if (client == null || client.keyboardHandler == null) {
            LOGGER.warn("Failed to copy GAS script: Minecraft keyboard is unavailable.");
            return;
        }
        client.keyboardHandler.setClipboard(GAS_SCRIPT_TEMPLATE);
        ChatOutput.post(Component.translatable("chatglot.config.gas_script_copied"));
    }

    private static List<String> collectModelOptions(List<String> cachedModels, String configuredModel, String defaultModel) {
        List<String> options = new ArrayList<>();
        addModelOptionUnique(options, defaultModel);
        for (String cachedModel : cachedModels) {
            addModelOptionUnique(options, cachedModel);
        }
        addModelOptionUnique(options, configuredModel);
        if (options.isEmpty()) {
            addModelOptionUnique(options, defaultModel);
        }
        return options;
    }

    private static void addModelOptionUnique(List<String> options, String candidate) {
        String normalized = normalizeModelValue(candidate);
        if (normalized.isBlank()) {
            return;
        }
        for (String existing : options) {
            if (existing.equalsIgnoreCase(normalized)) {
                return;
            }
        }
        options.add(normalized);
    }

    private static String resolveModelFromInput(String input, List<String> options, String fallback) {
        String normalized = normalizeModelValue(input);
        if (normalized.isBlank()) {
            return fallback;
        }
        for (String option : options) {
            if (option.equalsIgnoreCase(normalized)) {
                return option;
            }
        }
        return normalized;
    }

    private static String normalizeModelValue(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.trim();
    }

    private static List<MinecraftLanguageOption> collectLanguageOptions(Minecraft client) {
        return MinecraftLanguageCatalog.collect(client).stream()
            .map(option -> new MinecraftLanguageOption(option.code(), ConfigText.literal(option.label())))
            .toList();
    }

    private static MinecraftLanguageOption resolveCurrentLanguageOption(Minecraft client, List<MinecraftLanguageOption> options) {
        if (client == null || client.getLanguageManager() == null) {
            return options.getFirst();
        }
        return findOptionByCode(options, client.getLanguageManager().getSelected()).orElse(options.getFirst());
    }

    private static MinecraftLanguageOption resolveSelectedLanguageOption(
        List<MinecraftLanguageOption> options,
        MinecraftLanguageOption currentLanguageOption,
        MinecraftLanguageOption defaultLanguageOption,
        String configuredTargetLanguage
    ) {
        if (LanguageUtil.isMinecraftDefaultTarget(configuredTargetLanguage)) {
            return defaultLanguageOption;
        }
        String normalizedConfiguredCode = normalizeLanguageCode(configuredTargetLanguage);
        if (!normalizedConfiguredCode.isBlank()) {
            for (MinecraftLanguageOption option : options) {
                if (normalizeLanguageCode(option.code()).equals(normalizedConfiguredCode)) {
                    return option;
                }
            }
        }
        String normalizedConfigured = LanguageUtil.normalizeTargetLanguage(configuredTargetLanguage);
        if (!normalizedConfigured.isBlank()) {
            String normalizedCurrent = LanguageUtil.normalizeTargetLanguage(currentLanguageOption.code());
            if (normalizedConfigured.equals(normalizedCurrent)) {
                return currentLanguageOption;
            }
            for (MinecraftLanguageOption option : options) {
                if (normalizedConfigured.equals(LanguageUtil.normalizeTargetLanguage(option.code()))) {
                    return option;
                }
            }
        }
        return currentLanguageOption;
    }

    private static MinecraftLanguageOption resolveOutgoingTargetLanguageOption(
        List<MinecraftLanguageOption> options,
        MinecraftLanguageOption currentLanguageOption,
        String configuredTargetLanguage
    ) {
        Optional<MinecraftLanguageOption> exact = findOptionByCode(options, configuredTargetLanguage);
        if (exact.isPresent()) {
            return exact.orElseThrow();
        }
        // The outgoing default is language-neutral "en", while Minecraft's catalog usually
        // stores English as en_us. Resolve that default before falling back to the UI language.
        if ("en".equals(normalizeLanguageCode(configuredTargetLanguage))) {
            Optional<MinecraftLanguageOption> english = findOptionByCode(options, "en_us");
            if (english.isEmpty()) {
                english = findOptionByCode(options, "en");
            }
            if (english.isPresent()) {
                return english.orElseThrow();
            }
        }
        return resolveSelectedLanguageOption(
            options, currentLanguageOption, currentLanguageOption, configuredTargetLanguage);
    }

    private static MinecraftLanguageOption createDefaultLanguageOption(MinecraftLanguageOption currentLanguageOption) {
        return new MinecraftLanguageOption(
            LanguageUtil.MINECRAFT_DEFAULT_TARGET,
            ConfigText.translatable("chatglot.config.target_language.default", currentLanguageOption.label().component())
        );
    }

    private static List<MinecraftLanguageOption> prependDefaultOption(
        MinecraftLanguageOption defaultOption,
        List<MinecraftLanguageOption> languageOptions
    ) {
        List<MinecraftLanguageOption> result = new ArrayList<>(languageOptions.size() + 1);
        result.add(defaultOption);
        result.addAll(languageOptions);
        return result;
    }

    private static Optional<MinecraftLanguageOption> findOptionByCode(List<MinecraftLanguageOption> options, String languageCode) {
        String normalizedCode = normalizeLanguageCode(languageCode);
        if (normalizedCode.isBlank()) {
            return Optional.empty();
        }
        for (MinecraftLanguageOption option : options) {
            if (normalizeLanguageCode(option.code()).equals(normalizedCode)) {
                return Optional.of(option);
            }
        }
        return Optional.empty();
    }

    private static String normalizeLanguageCode(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return value.trim().replace('-', '_').toLowerCase(Locale.ROOT);
    }

    private static String toStoredTargetLanguage(String optionCode) {
        if (LanguageUtil.isMinecraftDefaultTarget(optionCode)) {
            return LanguageUtil.MINECRAFT_DEFAULT_TARGET;
        }
        return normalizeLanguageCode(optionCode);
    }

    private static ConfigText resolvedUrlText(ChatglotConfig config) {
        String url = (config.localBackendBaseUrl == null || config.localBackendBaseUrl.isBlank())
            ? "http://127.0.0.1:" + config.localBackendPort
            : config.localBackendBaseUrl.trim();
        return ConfigText.translatable("chatglot.config.local_backend_resolved_url", url);
    }

    private static ConfigText resolvedSharedDirText(ChatglotRuntime runtime, ChatglotConfig config) {
        return ConfigText.translatable("chatglot.config.local_backend_resolved_shared_dir",
            LocalBackendPaths.resolveSharedRoot(config, runtime.configDir()).toString());
    }

    private static ConfigText resolvedModelPathText(ChatglotRuntime runtime, ChatglotConfig config) {
        return ConfigText.translatable("chatglot.config.local_backend_resolved_model_path",
            LocalBackendPaths.resolveModelPath(config, LocalBackendPaths.resolveSharedRoot(config, runtime.configDir())).toString());
    }

    private static ConfigText resolvedLogFileText(ChatglotRuntime runtime, ChatglotConfig config) {
        return ConfigText.translatable("chatglot.config.local_backend_log_file",
            LocalBackendPaths.logFile(LocalBackendPaths.resolveSharedRoot(config, runtime.configDir())).toString());
    }

    private static BooleanOption booleanOption(String id, String nameKey, boolean defaultValue) {
        return new BooleanOption(id, ConfigText.translatable(nameKey), ConfigText.empty(), defaultValue);
    }

    private static IntegerOption integerOption(String id, String nameKey, int defaultValue, int min, int max, int step) {
        return new IntegerOption(id, ConfigText.translatable(nameKey), ConfigText.empty(), defaultValue, min, max, step);
    }

    private static StringOption stringOption(String id, String nameKey, String defaultValue, int maxLength) {
        return new StringOption(id, ConfigText.translatable(nameKey), ConfigText.empty(), defaultValue, maxLength);
    }

    private static <T> SelectorOption<T> selectorOption(
        String id,
        String nameKey,
        T defaultValue,
        List<T> choices,
        ValueCodec<T> codec,
        java.util.function.Function<T, ConfigText> labelFactory
    ) {
        return             new SelectorOption<>(id, ConfigText.translatable(nameKey), ConfigText.empty(), defaultValue, choices, codec, labelFactory);
    }

    private static StringCodec stringCodec() {
        return new StringCodec();
    }

    private static final class StringCodec implements ValueCodec<String> {
        @Override public String encode(String value) { return value; }
        @Override public String decode(String value) { return value; }
    }

    /** Selector codec for the numeric voice pool size, whose 0 means the automatic rule. */
    private static final class IntegerCodec implements ValueCodec<Integer> {
        @Override public String encode(Integer value) { return Integer.toString(value); }

        @Override public Integer decode(String value) {
            try {
                return Math.clamp(Integer.parseInt(value), 0, 4);
            } catch (NumberFormatException invalid) {
                return 0;
            }
        }
    }

    private record MinecraftLanguageOption(String code, ConfigText label) {
        ConfigText labelText() {
            return label;
        }

        // ModDeck decodes persisted selector values before it can reuse the options built for
        // the current resource catalog. The decoder therefore creates a fresh option object;
        // selector membership must be based on the stable language code rather than the label
        // object, which may differ between the saved value and the current resource pack.
        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof MinecraftLanguageOption that)) {
                return false;
            }
            return normalizeLanguageCode(code).equals(normalizeLanguageCode(that.code));
        }

        @Override
        public int hashCode() {
            return normalizeLanguageCode(code).hashCode();
        }
    }

    private enum ProviderOption {
        DEFAULT("default"),
        GAS("gas"),
        DEEPL("deepl"),
        GOOGLE("google"),
        CODEX("codex"),
        TRANSLATEGEMMA_LOCAL("translategemma_local"),
        AZURE("azure"),
        OPENAI("openai"),
        CUSTOM_LLM("custom_llm"),
        GEMINI("gemini"),
        ANTHROPIC("anthropic");

        private final String id;

        ProviderOption(String id) {
            this.id = id;
        }

        private String id() {
            return id;
        }

        private static ProviderOption fromConfigValue(String value) {
            if (value == null || value.isBlank()) {
                return DEFAULT;
            }
            return switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "default", "google_web" -> DEFAULT;
                case "gas" -> GAS;
                case "deepl" -> DEEPL;
                case "google" -> GOOGLE;
                case "codex" -> CODEX;
                case "azure" -> AZURE;
                case "openai" -> OPENAI;
                case "custom_llm", "openai_compatible" -> CUSTOM_LLM;
                case "gemini" -> GEMINI;
                case "anthropic" -> ANTHROPIC;
                case "translategemma_local" -> TRANSLATEGEMMA_LOCAL;
                default -> DEFAULT;
            };
        }
    }

    private enum OpenAiCompatibleProtocolOption {
        OPEN_RESPONSES(ChatglotConfig.OPENAI_COMPATIBLE_PROTOCOL_OPEN_RESPONSES),
        CHAT_COMPLETIONS(ChatglotConfig.OPENAI_COMPATIBLE_PROTOCOL_CHAT_COMPLETIONS);

        private final String id;

        OpenAiCompatibleProtocolOption(String id) {
            this.id = id;
        }

        private String id() {
            return id;
        }

        private static OpenAiCompatibleProtocolOption fromConfigValue(String value) {
            if (ChatglotConfig.OPENAI_COMPATIBLE_PROTOCOL_CHAT_COMPLETIONS.equals(value)) {
                return CHAT_COMPLETIONS;
            }
            return OPEN_RESPONSES;
        }
    }

    private enum OpenAiCompatibleReasoningOption {
        AUTO(""),
        NONE("none"),
        LOW("low"),
        MEDIUM("medium"),
        HIGH("high");

        private final String id;

        OpenAiCompatibleReasoningOption(String id) {
            this.id = id;
        }

        private String id() {
            return id;
        }

        private static OpenAiCompatibleReasoningOption fromConfigValue(String value) {
            return switch (ChatglotConfig.normalizeCompatibleReasoningEffort(value)) {
                case "none" -> NONE;
                case "low" -> LOW;
                case "medium" -> MEDIUM;
                case "high" -> HIGH;
                default -> AUTO;
            };
        }
    }

    private enum CodexReasoningOption {
        LOW(ChatglotConfig.CODEX_REASONING_EFFORT_LOW),
        MEDIUM(ChatglotConfig.CODEX_REASONING_EFFORT_MEDIUM),
        HIGH(ChatglotConfig.CODEX_REASONING_EFFORT_HIGH),
        EXTRA_HIGH(ChatglotConfig.CODEX_REASONING_EFFORT_EXTRA_HIGH);

        private final String apiValue;

        CodexReasoningOption(String apiValue) {
            this.apiValue = apiValue;
        }

        private String apiValue() {
            return apiValue;
        }

        private static CodexReasoningOption fromConfigValue(String value) {
            return switch (ChatglotConfig.normalizeCodexReasoningEffort(value)) {
                case ChatglotConfig.CODEX_REASONING_EFFORT_LOW -> LOW;
                case ChatglotConfig.CODEX_REASONING_EFFORT_HIGH -> HIGH;
                case ChatglotConfig.CODEX_REASONING_EFFORT_EXTRA_HIGH -> EXTRA_HIGH;
                default -> MEDIUM;
            };
        }
    }

    private static final class ProviderCodec implements ValueCodec<ProviderOption> {
        @Override
        public String encode(ProviderOption value) {
            return value.id();
        }

        @Override
        public ProviderOption decode(String value) {
            return ProviderOption.fromConfigValue(value);
        }
    }

    private static final class LanguageOptionCodec implements ValueCodec<MinecraftLanguageOption> {
        @Override
        public String encode(MinecraftLanguageOption value) {
            return value.code();
        }

        @Override
        public MinecraftLanguageOption decode(String value) {
            // Decoding is never used for language options because we always resolve
            // the persisted code back to a built option in the construction phase.
            // Returning the default keeps the codec contract satisfied for storage load.
            return new MinecraftLanguageOption(value, ConfigText.literal(value));
        }
    }

    private static final class EnumCodec<E extends Enum<E>> implements ValueCodec<E> {
        private final Class<E> type;

        private EnumCodec(Class<E> type) {
            this.type = type;
        }

        @Override
        public String encode(E value) {
            return value.name();
        }

        @Override
        public E decode(String value) {
            return Enum.valueOf(type, value);
        }
    }
}
